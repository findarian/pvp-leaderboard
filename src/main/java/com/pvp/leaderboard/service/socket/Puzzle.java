package com.pvp.leaderboard.service.socket;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Finds the answer to a server challenge: for each of 16 parts, the first nonce n from 0 for which
 * scrypt("challenge:part:n", empty salt, N=16384, r=8, p=1, 32 bytes) starts with {@code bits} zero bits,
 * joined by "-". One try at a time on its own lowest-priority daemon thread, each followed by a pause as
 * long as the try; gives up after 30 seconds.
 */
public final class Puzzle {
	private static final int PARTS = 16, N = 1 << 14, W = 256;
	private static final long LIMIT_MS = 30_000;

	private final CompletableFuture<String> out = new CompletableFuture<>();
	private final StringBuilder nonce = new StringBuilder();
	private final String challenge;
	private final int bits;
	private final long end;
	private final ScheduledThreadPoolExecutor ex;
	private int[] v;
	private int part, n;

	private Puzzle(String challenge, int bits, long limitMs, ScheduledThreadPoolExecutor ex) {
		this.challenge = challenge;
		this.bits = bits;
		this.end = System.nanoTime() + limitMs * 1_000_000L;
		this.ex = ex;
	}

	/** Completes with the answer, or exceptionally with a TimeoutException after 30 seconds. */
	public static CompletableFuture<String> solve(String challenge, int bits) {
		return solve(challenge, bits, LIMIT_MS);
	}

	static CompletableFuture<String> solve(String challenge, int bits, long limitMs) {
		ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
			Thread t = new Thread(r, "pvp-puzzle");
			t.setDaemon(true);
			t.setPriority(Thread.MIN_PRIORITY);
			return t;
		});
		Puzzle p = new Puzzle(challenge, bits, limitMs, ex);
		p.out.whenComplete((s, e) -> ex.shutdownNow());
		ex.execute(p::step);
		return p.out;
	}

	private void step() {
		try {
			if (out.isDone()) {
				return;
			}
			if (System.nanoTime() > end) {
				throw new TimeoutException();
			}
			long t0 = System.nanoTime();
			if (v == null) {
				v = new int[N * W];
			}
			if (zeros(hash(challenge + ":" + part + ":" + n))) {
				nonce.append(part == 0 ? "" : "-").append(n);
				n = 0;
				if (++part == PARTS) {
					out.complete(nonce.toString());
					return;
				}
			}
			else {
				n++;
			}
			ex.schedule(this::step, System.nanoTime() - t0, TimeUnit.NANOSECONDS);
		}
		catch (Exception e) {
			out.completeExceptionally(e);
		}
	}

	private boolean zeros(byte[] h) {
		for (int i = 0; i < bits; i++) {
			if ((h[i >> 3] & (0x80 >> (i & 7))) != 0) {
				return false;
			}
		}
		return true;
	}

	private byte[] hash(String input) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(input.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		int[] x = new int[W], y = new int[W], t = new int[16];
		for (int i = 0; i < W / 8; i++) {
			mac.update(ByteBuffer.allocate(4).putInt(i + 1).array());
			ByteBuffer.wrap(mac.doFinal()).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(x, i * 8, 8);
		}
		for (int i = 0; i < N; i++) {
			System.arraycopy(x, 0, v, i * W, W);
			mix(x, y, t);
		}
		for (int i = 0; i < N; i++) {
			int j = (x[W - 16] & (N - 1)) * W;
			for (int k = 0; k < W; k++) {
				x[k] ^= v[j + k];
			}
			mix(x, y, t);
		}
		ByteBuffer b = ByteBuffer.allocate(W * 4).order(ByteOrder.LITTLE_ENDIAN);
		b.asIntBuffer().put(x);
		mac.update(b.array());
		mac.update(new byte[]{0, 0, 0, 1});
		return mac.doFinal();
	}

	private static void mix(int[] b, int[] y, int[] t) {
		System.arraycopy(b, W - 16, t, 0, 16);
		for (int i = 0; i < W / 16; i++) {
			for (int k = 0; k < 16; k++) {
				t[k] ^= b[i * 16 + k];
			}
			salsa(t);
			System.arraycopy(t, 0, y, ((i & 1) * 8 + (i >> 1)) * 16, 16);
		}
		System.arraycopy(y, 0, b, 0, W);
	}

	private static void salsa(int[] b) {
		int x0 = b[0], x1 = b[1], x2 = b[2], x3 = b[3], x4 = b[4], x5 = b[5], x6 = b[6], x7 = b[7];
		int x8 = b[8], x9 = b[9], x10 = b[10], x11 = b[11], x12 = b[12], x13 = b[13], x14 = b[14], x15 = b[15];
		for (int i = 0; i < 4; i++) {
			x4 ^= Integer.rotateLeft(x0 + x12, 7);
			x8 ^= Integer.rotateLeft(x4 + x0, 9);
			x12 ^= Integer.rotateLeft(x8 + x4, 13);
			x0 ^= Integer.rotateLeft(x12 + x8, 18);
			x9 ^= Integer.rotateLeft(x5 + x1, 7);
			x13 ^= Integer.rotateLeft(x9 + x5, 9);
			x1 ^= Integer.rotateLeft(x13 + x9, 13);
			x5 ^= Integer.rotateLeft(x1 + x13, 18);
			x14 ^= Integer.rotateLeft(x10 + x6, 7);
			x2 ^= Integer.rotateLeft(x14 + x10, 9);
			x6 ^= Integer.rotateLeft(x2 + x14, 13);
			x10 ^= Integer.rotateLeft(x6 + x2, 18);
			x3 ^= Integer.rotateLeft(x15 + x11, 7);
			x7 ^= Integer.rotateLeft(x3 + x15, 9);
			x11 ^= Integer.rotateLeft(x7 + x3, 13);
			x15 ^= Integer.rotateLeft(x11 + x7, 18);
			x1 ^= Integer.rotateLeft(x0 + x3, 7);
			x2 ^= Integer.rotateLeft(x1 + x0, 9);
			x3 ^= Integer.rotateLeft(x2 + x1, 13);
			x0 ^= Integer.rotateLeft(x3 + x2, 18);
			x6 ^= Integer.rotateLeft(x5 + x4, 7);
			x7 ^= Integer.rotateLeft(x6 + x5, 9);
			x4 ^= Integer.rotateLeft(x7 + x6, 13);
			x5 ^= Integer.rotateLeft(x4 + x7, 18);
			x11 ^= Integer.rotateLeft(x10 + x9, 7);
			x8 ^= Integer.rotateLeft(x11 + x10, 9);
			x9 ^= Integer.rotateLeft(x8 + x11, 13);
			x10 ^= Integer.rotateLeft(x9 + x8, 18);
			x12 ^= Integer.rotateLeft(x15 + x14, 7);
			x13 ^= Integer.rotateLeft(x12 + x15, 9);
			x14 ^= Integer.rotateLeft(x13 + x12, 13);
			x15 ^= Integer.rotateLeft(x14 + x13, 18);
		}
		b[0] += x0;
		b[1] += x1;
		b[2] += x2;
		b[3] += x3;
		b[4] += x4;
		b[5] += x5;
		b[6] += x6;
		b[7] += x7;
		b[8] += x8;
		b[9] += x9;
		b[10] += x10;
		b[11] += x11;
		b[12] += x12;
		b[13] += x13;
		b[14] += x14;
		b[15] += x15;
	}
}
