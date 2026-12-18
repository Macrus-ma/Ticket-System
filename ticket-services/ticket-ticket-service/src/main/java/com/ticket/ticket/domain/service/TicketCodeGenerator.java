package com.ticket.ticket.domain.service;

import java.security.SecureRandom;

/**
 * 16 位随机票码：80 位安全随机数按 5 位一组编码为 Crockford Base32，
 * 去掉容易混淆的 I/L/O/U，便于工作人员手工输入。
 */
public final class TicketCodeGenerator {

    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int BYTE_LENGTH = 10;

    private TicketCodeGenerator() {
    }

    public static String generate() {
        byte[] bytes = new byte[BYTE_LENGTH];
        RANDOM.nextBytes(bytes);
        StringBuilder code = new StringBuilder(16);
        int buffer = 0;
        int bits = 0;
        for (byte value : bytes) {
            buffer = (buffer << 8) | (value & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                code.append(ALPHABET.charAt((buffer >> bits) & 31));
            }
        }
        return code.toString();
    }
}
