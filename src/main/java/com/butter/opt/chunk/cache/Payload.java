package com.butter.opt.chunk.cache;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** A growing little-endian byte buffer, reused by one thread. */
final class Payload {
	private ByteBuffer buffer = allocate(64 * 1024);

	private static ByteBuffer allocate(int size) {
		return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
	}

	Payload clear() {
		buffer.clear();
		return this;
	}

	/** The buffer with at least {@code bytes} free at its position. */
	ByteBuffer room(int bytes) {
		if (buffer.remaining() < bytes) {
			ByteBuffer larger = allocate(Math.max(buffer.capacity() * 2, buffer.position() + bytes));
			buffer.flip();
			larger.put(buffer);
			buffer = larger;
		}
		return buffer;
	}

	int size() {
		return buffer.position();
	}

	byte[] array() {
		return buffer.array();
	}

	/** Ready to read {@code size} bytes written straight into {@link #array()}. */
	ByteBuffer reading(int size) {
		buffer.clear();
		return buffer.limit(size);
	}
}
