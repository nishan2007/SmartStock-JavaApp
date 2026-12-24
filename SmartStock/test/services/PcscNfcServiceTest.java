package services;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class PcscNfcServiceTest {
    @Test
    void typicalBadgeNeedsOnlyHeaderAndFourDataReads() throws Exception {
        byte[] payload = BadgeCredentialService.generateBadgeId().getBytes(StandardCharsets.US_ASCII);
        byte[] tag = type2Tag(payload, 0);
        var pages = new java.util.ArrayList<Integer>();
        byte[] result = PcscNfcService.readType2Payload(page -> {
            pages.add(page);
            return java.util.Arrays.copyOfRange(tag, page * 4, page * 4 + 16);
        });
        assertArrayEquals(payload, result);
        assertEquals(java.util.List.of(0, 4, 8, 12, 16), pages);
    }

    @Test
    void extendedLengthAndLeadingPaddingRemainReadable() throws Exception {
        byte[] payload = new byte[255];
        java.util.Arrays.fill(payload, (byte) 'A');
        for (int padding : new int[]{0, 15}) {
            byte[] tag = type2Tag(payload, padding);
            assertArrayEquals(payload, PcscNfcService.readType2Payload(page ->
                    java.util.Arrays.copyOfRange(tag, page * 4, page * 4 + 16)));
        }
    }

    @Test
    void rejectsOversizedRecordAndShortReaderResponse() {
        byte[] tag = type2Tag(new byte[20], 0);
        tag[14] = 2;
        assertThrows(IllegalStateException.class, () -> PcscNfcService.readType2Payload(page ->
                java.util.Arrays.copyOfRange(tag, page * 4, page * 4 + 16)));
        assertThrows(javax.smartcardio.CardException.class, () -> PcscNfcService.readType2Payload(
                page -> page == 0 ? java.util.Arrays.copyOf(tag, 16) : new byte[2]));
    }

    private static byte[] type2Tag(byte[] payload, int padding) {
        byte[] tag = new byte[16 + 496];
        tag[12] = (byte) 0xe1;
        tag[14] = 496 / 8;
        byte[] record = PcscNfcService.wrapNdefTlv(PcscNfcService.encodeMimeNdef(payload));
        System.arraycopy(record, 0, tag, 16 + padding, record.length);
        return tag;
    }

    @Test
    void macPollsOnlySmartCardInterfacesByDefault() {
        assertTrue(MacNfcReader.readerInterface(11, null));
        assertTrue(MacNfcReader.readerInterface(255, "ACS ACR122U"));
        assertTrue(MacNfcReader.readerInterface(null, "ccid"));
        assertFalse(MacNfcReader.readerInterface(3, "HID"));
        assertFalse(MacNfcReader.readerInterface(null, null));
    }

    @Test
    void macReaderRejectsTruncatedRepliesAndKeepsNormalNoCardTimeoutsDistinct() throws Exception {
        var buffer = new ByteArrayOutputStream();
        var out = new DataOutputStream(buffer);
        out.writeByte(0);
        out.writeUTF("test badge");
        assertThrows(IOException.class, () -> MacNfcReader.reply(
                new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()))));
        out.writeUTF("test uid");
        assertEquals(new PcscNfcService.ReadResult("test badge", "test uid"), MacNfcReader.reply(
                new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()))));
        buffer.reset();
        out.writeByte(1);
        out.writeUTF("No card");
        assertThrows(PcscNfcService.NoCardPresentException.class, () -> MacNfcReader.reply(
                new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()))));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.MAC)
    void macWorkerValidatesRequestsBeforeHardwareAccessAndCanHandleMoreThanOneRequest() {
        for (int attempt = 0; attempt < 2; attempt++) {
            var error = assertThrows(ServerStoreKeyService.Rule.class, () -> MacNfcReader.request(
                    MacNfcReader.Operation.PREPARE, java.time.Duration.ZERO, "invalid"));
            assertEquals(400, error.status);
            assertEquals("INVALID_KEY_CARD", error.code);
            assertTrue(error.getMessage().contains("SmartStock key card"));
            assertFalse(error.getMessage().contains("invalid"));
        }
    }

    @Test
    void smartStockMimeRecordRoundTripsThroughType2Tlv() {
        byte[] payload = "SSB1-EMPLOYEE-000123".getBytes(StandardCharsets.UTF_8);
        byte[] tlv = PcscNfcService.wrapNdefTlv(PcscNfcService.encodeMimeNdef(payload));

        assertArrayEquals(payload, PcscNfcService.decodeMimeNdef(tlv));
    }

    @Test
    void rejectsCardsWithoutSmartStockNdefRecord() {
        assertThrows(IllegalStateException.class,
                () -> PcscNfcService.decodeMimeNdef(new byte[]{0x00, 0x00, (byte) 0xfe}));
    }

    @Test
    void smartStockRecordRoundTripsThroughMifareClassicDataBlocks() {
        byte[] payload = "SSB1-EMPLOYEE-000123".getBytes(StandardCharsets.UTF_8);

        byte[] record = PcscNfcService.encodeClassicRecord(payload);

        assertEquals(48, record.length);
        assertArrayEquals(payload, PcscNfcService.decodeClassicRecord(record));
    }

    @Test
    void rejectsCorruptedMifareClassicRecord() {
        byte[] record = PcscNfcService.encodeClassicRecord("SSB1-EMPLOYEE-000123".getBytes(StandardCharsets.UTF_8));
        record[8] ^= 0x01;

        assertThrows(IllegalStateException.class, () -> PcscNfcService.decodeClassicRecord(record));
    }

    @Test
    void detectsMifareClassicAndUltralightFromPcscStorageCardAtr() {
        assertEquals(PcscNfcService.CardFamily.MIFARE_CLASSIC, PcscNfcService.cardFamily(hex(
                "3B8F8001804F0CA000000306030001000000006A")));
        assertEquals(PcscNfcService.CardFamily.TYPE_2, PcscNfcService.cardFamily(hex(
                "3B8F8001804F0CA0000003060300030000000068")));
    }

    private static byte[] hex(String value) {
        return java.util.HexFormat.of().parseHex(value);
    }
}
