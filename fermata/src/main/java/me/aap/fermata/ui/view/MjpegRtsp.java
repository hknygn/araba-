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
 * Receives a Motion JPEG picture from a car camera over RTSP and hands out whole JPEG images.
 * Plain Java, so it can be run outside Android.
 */
final class MjpegRtsp {
	interface Listener {
		void onFrame(byte[] jpeg);

		void onStatus(String text);

		/** The first packets as they arrived, each after its length, for finding faults. */
		default void onSample(byte[] data) {
		}
	}

	/** Lets the caller keep the sockets on the Wi-Fi network that has the camera. */
	interface Sockets {
		void bind(Socket s) throws IOException;

		void bind(DatagramSocket s) throws IOException;
	}

	private final String url;
	private final Sockets sockets;
	private final Listener listener;
	private final Depacketizer jpeg = new Depacketizer();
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
	private ByteArrayOutputStream sample = new ByteArrayOutputStream();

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
		return "Paket: " + packets + ", kare: " + frames + "\n" + jpeg.firstPacket + "\n" + sdp;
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
			// A short stream is as useful to look at as a long one
			if (!closed) emitSample();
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
		if (sample != null) {
			sample.write(length >> 8);
			sample.write(length);
			sample.write(packet, 0, length);
			if (packets == 400) emitSample();
		}
		byte[] frame = jpeg.add(packet, length);
		if (frame != null) {
			frames++;
			listener.onFrame(frame);
		} else if ((frames == 0) && (packets >= 600)) {
			throw new IOException("Paketler geliyor ama resim oluşmuyor");
		}
	}

	private void emitSample() throws IOException {
		if ((sample == null) || (sample.size() == 0)) return;
		byte[] head = (report() + "\n--PAKETLER--\n").getBytes(StandardCharsets.UTF_8);
		ByteArrayOutputStream all = new ByteArrayOutputStream(head.length + sample.size());
		all.write(head);
		sample.writeTo(all);
		sample = null;
		listener.onSample(all.toByteArray());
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

	/**
	 * Joins RTP packets into JPEG images. Takes both the standard form (RFC 2435, the image
	 * headers rebuilt here) and cameras that cut a whole JPEG file into the packets.
	 */
	static final class Depacketizer {
		private final ByteArrayOutputStream frame = new ByteArrayOutputStream(1 << 18);
		private boolean collecting;
		private boolean wholeFiles;
		private int nextSeq = -1;
		private int nextOffset;
		private byte[] tables;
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
			if (pos >= end) return null;
			if (firstPacket.isEmpty()) firstPacket = hex(p, pos, Math.min(end, pos + 32));
			if ((nextSeq >= 0) && (seq != nextSeq)) collecting = false; // A packet was lost
			nextSeq = (seq + 1) & 0xFFFF;

			if (startsImage(p, pos, end)) {
				wholeFiles = true;
				begin();
				frame.write(p, pos, end - pos);
			} else if (startsImage(p, pos + 8, end)) {
				wholeFiles = true;
				begin();
				frame.write(p, pos + 8, end - pos - 8);
			} else if (wholeFiles) {
				if (!collecting) return null;
				// Later packets may carry the 8 byte header too, with the offset in it
				int skip = ((end - pos > 8) && (u24(p, pos + 1) == frame.size())) ? 8 : 0;
				frame.write(p, pos + skip, end - pos - skip);
			} else if (!standard(p, pos, end)) {
				return null;
			}

			if (!collecting || !marker) return null;
			collecting = false;
			byte[] data = frame.toByteArray();
			int n = data.length;
			if ((n >= 2) && ((data[n - 2] & 0xFF) == 0xFF) && ((data[n - 1] & 0xFF) == 0xD9)) {
				return data;
			}
			frame.write(0xFF);
			frame.write(0xD9);
			return frame.toByteArray();
		}

		private void begin() {
			frame.reset();
			collecting = true;
			nextOffset = 0;
		}

		private boolean standard(byte[] p, int pos, int end) {
			if (pos + 8 > end) return false;
			int offset = u24(p, pos + 1);
			int type = p[pos + 4] & 0xFF;
			int q = p[pos + 5] & 0xFF;
			int w = p[pos + 6] & 0xFF;
			int h = p[pos + 7] & 0xFF;
			pos += 8;
			int restart = 0;
			if ((type >= 64) && (type < 128)) {
				if (pos + 4 > end) return false;
				restart = u16(p, pos);
				pos += 4;
			}
			if (offset == 0) {
				if (q >= 128) {
					if (pos + 4 > end) return false;
					int len = u16(p, pos + 2);
					pos += 4;
					if (pos + len > end) return false;
					if (len >= 64) {
						tables = new byte[len];
						System.arraycopy(p, pos, tables, 0, len);
						pos += len;
					}
				} else {
					tables = tables(q);
				}
				if (tables == null) return false;
				begin();
				byte[] header = header(type & 63, (w == 0 ? 256 : w) * 8, (h == 0 ? 256 : h) * 8,
						tables, restart);
				frame.write(header, 0, header.length);
			}
			if (!collecting || (offset != nextOffset)) {
				collecting = false;
				return false;
			}
			frame.write(p, pos, end - pos);
			nextOffset += end - pos;
			return true;
		}

		private static boolean startsImage(byte[] p, int pos, int end) {
			return (pos + 3 <= end) && ((p[pos] & 0xFF) == 0xFF) && ((p[pos + 1] & 0xFF) == 0xD8) &&
					((p[pos + 2] & 0xFF) == 0xFF);
		}

		private static int u16(byte[] p, int i) {
			return ((p[i] & 0xFF) << 8) | (p[i + 1] & 0xFF);
		}

		private static int u24(byte[] p, int i) {
			return ((p[i] & 0xFF) << 16) | u16(p, i + 1);
		}

		private static String hex(byte[] p, int from, int to) {
			StringBuilder b = new StringBuilder("İlk paket:");
			for (int i = from; i < to; i++) b.append(String.format(Locale.ROOT, " %02x", p[i] & 0xFF));
			return b.toString();
		}

		/** Standard quantisation tables scaled by Q, as given in RFC 2435 appendix A. */
		private static byte[] tables(int q) {
			int[] luma = {16, 11, 12, 14, 12, 10, 16, 14, 13, 14, 18, 17, 16, 19, 24, 40,
					26, 24, 22, 22, 24, 49, 35, 37, 29, 40, 58, 51, 61, 60, 57, 51,
					56, 55, 64, 72, 92, 78, 64, 68, 87, 69, 55, 56, 80, 109, 81, 87,
					95, 98, 103, 104, 103, 62, 77, 113, 121, 112, 100, 120, 92, 101, 103, 99};
			int[] head = {17, 18, 18, 24, 21, 24, 47, 26, 26, 47, 99, 66, 56, 66};
			int f = Math.max(1, Math.min(99, q));
			f = (f < 50) ? 5000 / f : 200 - f * 2;
			byte[] t = new byte[128];
			for (int i = 0; i < 64; i++) {
				int chroma = (i < head.length) ? head[i] : 99;
				t[i] = (byte) Math.max(1, Math.min(255, (luma[i] * f + 50) / 100));
				t[64 + i] = (byte) Math.max(1, Math.min(255, (chroma * f + 50) / 100));
			}
			return t;
		}

		/**
		 * The JPEG headers in front of the scan. No Huffman tables are written: Android's
		 * decoder uses the standard ones, which are what RTP/JPEG requires.
		 */
		private static byte[] header(int type, int width, int height, byte[] tables, int restart) {
			ByteArrayOutputStream o = new ByteArrayOutputStream(700);
			o.write(0xFF);
			o.write(0xD8);
			int count = Math.min(2, tables.length / 64);
			for (int i = 0; i < count; i++) {
				segment(o, 0xDB, 65);
				o.write(i);
				o.write(tables, i * 64, 64);
			}
			if (restart > 0) {
				segment(o, 0xDD, 2);
				word(o, restart);
			}
			segment(o, 0xC0, 15);
			o.write(8);
			word(o, height);
			word(o, width);
			o.write(3);
			int chroma = (count > 1) ? 1 : 0;
			int[] components = {1, (type == 0) ? 0x21 : 0x22, 0, 2, 0x11, chroma, 3, 0x11, chroma};
			for (int c : components) o.write(c);
			segment(o, 0xDA, 10);
			int[] scan = {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0};
			for (int c : scan) o.write(c);
			return o.toByteArray();
		}

		private static void segment(ByteArrayOutputStream o, int code, int dataLength) {
			o.write(0xFF);
			o.write(code);
			word(o, dataLength + 2);
		}

		private static void word(ByteArrayOutputStream o, int v) {
			o.write((v >> 8) & 0xFF);
			o.write(v & 0xFF);
		}
	}
}
