package me.aap.fermata.ui.view;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Receives the car camera's picture over RTSP and hands out H.264 frames with start codes.
 * The camera (JieLi chip) calls the stream Motion JPEG and wraps it as RTP/JPEG, but each frame
 * inside is H.264 with 4 byte lengths. Plain Java, so it can be run outside Android.
 */
final class MjpegRtsp {
	interface Listener {
		void onFrame(byte[] h264);

		void onStatus(String text);
	}

	/** Lets the caller keep the sockets on the Wi-Fi network that has the camera. */
	interface Sockets {
		void bind(Socket s) throws IOException;

		void bind(DatagramSocket s) throws IOException;
	}

	private final String url;
	private final Sockets sockets;
	private final Listener listener;
	private final Depacketizer depacketizer = new Depacketizer();
	private volatile boolean closed;
	private Socket tcp;
	private DatagramSocket udp;
	private DataInputStream in;
	private OutputStream out;
	private int cseq;
	private String session;
	private String sdp = "";
	private int packets;
	private int frames;

	MjpegRtsp(String url, Sockets sockets, Listener listener) {
		this.url = url;
		this.sockets = sockets;
		this.listener = listener;
	}

	void close() {
		closed = true;
		closeSockets();
	}

	/** What arrived, for working out why no picture shows. */
	String report() {
		return "Paket: " + packets + ", kare: " + frames + "\n" + depacketizer.firstPacket + "\n" + sdp;
	}

	/** Blocks until closed; throws if the camera cannot be reached or stops sending. */
	void run(boolean overTcp) throws IOException {
		try {
			URI uri = URI.create(url);
			tcp = new Socket();
			sockets.bind(tcp);
			tcp.connect(new InetSocketAddress(uri.getHost(), uri.getPort()), 5000);
			tcp.setSoTimeout(6000);
			in = new DataInputStream(new BufferedInputStream(tcp.getInputStream(), 65536));
			out = tcp.getOutputStream();

			request("OPTIONS", url, "");
			Response desc = request("DESCRIBE", url, "Accept: application/sdp\r\n");
			sdp = desc.body;
			String base = desc.headers.getOrDefault("content-base", url);
			String track = videoControl(sdp, base);

			String transport;
			if (overTcp) {
				transport = "RTP/AVP/TCP;unicast;interleaved=0-1";
			} else {
				udp = new DatagramSocket(null);
				sockets.bind(udp);
				udp.bind(new InetSocketAddress(0));
				udp.setReceiveBufferSize(2 * 1024 * 1024);
				udp.setSoTimeout(6000);
				int port = udp.getLocalPort();
				transport = "RTP/AVP;unicast;client_port=" + port + "-" + (port + 1);
			}
			request("SETUP", track, "Transport: " + transport + "\r\n");
			request("PLAY", url, "Range: npt=0.000-\r\n");
			listener.onStatus("Görüntü bekleniyor…");
			if (overTcp) readInterleaved();
			else readDatagrams();
		} finally {
			closeSockets();
		}
	}

	private void readInterleaved() throws IOException {
		long keepAlive = System.currentTimeMillis();
		byte[] packet = new byte[65536];
		while (!closed) {
			int first = in.readUnsignedByte();
			if (first != '$') {
				// An answer to a keep-alive: skip its lines
				while (!closed && !readLine().isEmpty()) {
					// Nothing to use
				}
				continue;
			}
			int channel = in.readUnsignedByte();
			int length = in.readUnsignedShort();
			in.readFully(packet, 0, length);
			if (channel == 0) accept(packet, length);
			keepAlive = keepAlive(keepAlive);
		}
	}

	private void readDatagrams() throws IOException {
		long keepAlive = System.currentTimeMillis();
		byte[] buf = new byte[65536];
		DatagramPacket p = new DatagramPacket(buf, buf.length);
		while (!closed) {
			p.setLength(buf.length);
			udp.receive(p);
			accept(buf, p.getLength());
			keepAlive = keepAlive(keepAlive);
		}
	}

	private long keepAlive(long last) throws IOException {
		long now = System.currentTimeMillis();
		if (now - last < 20000) return last;
		send("OPTIONS", url, "");
		return now;
	}

	private void accept(byte[] packet, int length) throws IOException {
		packets++;
		byte[] frame = depacketizer.add(packet, length);
		if (frame != null) {
			frames++;
			listener.onFrame(frame);
		} else if ((frames == 0) && (packets >= 600)) {
			throw new IOException("Paketler geliyor ama resim oluşmuyor");
		}
	}

	private void send(String method, String target, String headers) throws IOException {
		String msg = method + ' ' + target + " RTSP/1.0\r\nCSeq: " + (++cseq) +
				"\r\nUser-Agent: Yol\r\n" + ((session == null) ? "" : "Session: " + session + "\r\n") +
				headers + "\r\n";
		out.write(msg.getBytes(StandardCharsets.US_ASCII));
		out.flush();
	}

	private Response request(String method, String target, String headers) throws IOException {
		send(method, target, headers);
		Response r = new Response();
		String status = readLine();
		while (status.isEmpty()) status = readLine();
		for (String line = readLine(); !line.isEmpty(); line = readLine()) {
			int i = line.indexOf(':');
			if (i > 0) {
				r.headers.put(line.substring(0, i).trim().toLowerCase(Locale.ROOT),
						line.substring(i + 1).trim());
			}
		}
		int length = Integer.parseInt(r.headers.getOrDefault("content-length", "0"));
		if ((length < 0) || (length > 65536)) throw new IOException("Bad length " + length);
		byte[] body = new byte[length];
		in.readFully(body);
		r.body = new String(body, StandardCharsets.UTF_8);
		if (!status.contains(" 200")) throw new IOException(method + ": " + status);
		String s = r.headers.get("session");
		if (s != null) session = s.split(";")[0].trim();
		return r;
	}

	private String readLine() throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		for (int c = in.read(); c != '\n'; c = in.read()) {
			if (c < 0) throw new IOException("Kamera bağlantıyı kapattı");
			if (c != '\r') line.write(c);
			if (line.size() > 4096) throw new IOException("Beklenmeyen cevap");
		}
		return line.toString("UTF-8");
	}

	private static String videoControl(String sdp, String base) {
		boolean video = false;
		for (String line : sdp.split("\r?\n")) {
			if (line.startsWith("m=")) video = line.startsWith("m=video");
			else if (video && line.startsWith("a=control:")) {
				String c = line.substring(10).trim();
				if (c.startsWith("rtsp://")) return c;
				if (c.equals("*")) return base;
				return base.endsWith("/") ? base + c : base + '/' + c;
			}
		}
		return base;
	}

	private void closeSockets() {
		try {
			if (udp != null) udp.close();
			if (tcp != null) tcp.close();
		} catch (IOException ignored) {
			// Closing anyway
		}
	}

	private static final class Response {
		final Map<String, String> headers = new HashMap<>();
		String body = "";
	}

	/** Joins RTP packets into frames; a frame with a lost packet is dropped. */
	static final class Depacketizer {
		private final ByteArrayOutputStream frame = new ByteArrayOutputStream(1 << 17);
		private boolean collecting;
		private int nextSeq = -1;
		String firstPacket = "";

		byte[] add(byte[] p, int length) {
			if (length < 12) return null;
			boolean marker = (p[1] & 0x80) != 0;
			int seq = u16(p, 2);
			int pos = 12 + (p[0] & 0x0F) * 4;
			int end = length;
			if ((p[0] & 0x20) != 0) end -= p[end - 1] & 0xFF;
			if ((p[0] & 0x10) != 0) {
				if (pos + 4 > end) return null;
				pos += 4 + 4 * u16(p, pos + 2);
			}
			// The 8 byte RTP/JPEG header: only the offset in the frame matters here
			if (pos + 8 >= end) return null;
			if (firstPacket.isEmpty()) firstPacket = hex(p, pos, Math.min(end, pos + 32));
			if ((nextSeq >= 0) && (seq != nextSeq)) collecting = false;
			nextSeq = (seq + 1) & 0xFFFF;
			int offset = ((p[pos + 1] & 0xFF) << 16) | u16(p, pos + 2);
			pos += 8;
			if (offset == 0) {
				frame.reset();
				collecting = true;
			}
			if (!collecting || (offset != frame.size())) {
				collecting = false;
				return null;
			}
			frame.write(p, pos, end - pos);
			if (!marker) return null;
			collecting = false;
			return toStartCodes(frame.toByteArray());
		}

		/**
		 * Puts a start code where each length stands. The length of a picture part does not
		 * count the same way as that of the settings, so the picture runs to the frame's end.
		 */
		static byte[] toStartCodes(byte[] f) {
			int i = 0;
			while (i + 5 <= f.length) {
				int n = (u16(f, i) << 16) | u16(f, i + 2);
				int type = f[i + 4] & 0x1F;
				boolean settings = (type == 7) || (type == 8);
				f[i] = 0;
				f[i + 1] = 0;
				f[i + 2] = 0;
				f[i + 3] = 1;
				if (!settings) return f;
				if ((n <= 0) || (n > f.length - i - 4)) return null;
				i += 4 + n;
			}
			return (i == f.length) ? f : null;
		}

		private static int u16(byte[] p, int i) {
			return ((p[i] & 0xFF) << 8) | (p[i + 1] & 0xFF);
		}

		private static String hex(byte[] p, int from, int to) {
			StringBuilder b = new StringBuilder("İlk paket:");
			for (int i = from; i < to; i++) b.append(String.format(Locale.ROOT, " %02x", p[i] & 0xFF));
			return b.toString();
		}
	}
}
