import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

class NtfsSizeReaderTest {
    private static final int ATTRIBUTE = 48;

    @Test
    void readsResidentDataIncludingEmptyAndExactBoundaryPayloads() throws Exception {
        for (int length : new int[] {0, 1, 8}) {
            byte[] record = resident(32, 24, length);
            assertEquals(length, size(record, record.length));
        }
    }

    @Test
    void rejectsResidentValuesOutsideTheirOwnAttribute() throws Exception {
        for (int[] fields : new int[][] {{16, 24, 7}, {32, 16, 1},
                {32, 33, 0}, {32, 24, 9}, {32, 24, -1}}) {
            byte[] record = resident(fields[0], fields[1], fields[2]);
            assertEquals(-1, size(record, record.length),
                    "Resident header and payload must fit the declared attribute");
        }
    }

    @Test
    void readsFirstNonresidentExtentWith64BitLogicalSize() throws Exception {
        for (long length : new long[] {0, 1, 5_000_000_000L, Long.MAX_VALUE}) {
            byte[] record = nonresident(64, 0, length);
            assertEquals(length, size(record, record.length));
        }
    }

    @Test
    void rejectsTruncatedNonresidentHeaderEvenWhenFollowingBytesLookLikeSize() throws Exception {
        for (int length : new int[] {16, 24, 48, 56}) {
            byte[] record = nonresident(length, 0, 123_456_789L);
            assertEquals(-1, size(record, record.length));
        }
    }

    @Test
    void skipsNamedStreamsAndLaterExtents() throws Exception {
        byte[] record = nonresident(72, 0, 99);
        record[ATTRIBUTE + 9] = 1;
        putShort(record, ATTRIBUTE + 10, 64);
        putShort(record, ATTRIBUTE + 64, 'x');
        assertEquals(-1, size(record, record.length));
        record = nonresident(64, 1, 99);
        assertEquals(-1, size(record, record.length));
        record = nonresident(64, 0, -1);
        assertEquals(-1, size(record, record.length));
    }

    @Test
    void walksPastNamedStreamToFindUnnamedData() throws Exception {
        byte[] record = resident(32, 26, 3);
        record[ATTRIBUTE + 9] = 1;
        putShort(record, ATTRIBUTE + 10, 24);
        putShort(record, ATTRIBUTE + 24, 'x');
        putInt(record, ATTRIBUTE + 32, 0x80);
        putInt(record, ATTRIBUTE + 36, 32);
        putInt(record, ATTRIBUTE + 48, 7);
        putShort(record, ATTRIBUTE + 52, 24);
        assertEquals(7, size(record, record.length));
    }

    @Test
    void rejectsInvalidAndOverflowingAttributeLengths() throws Exception {
        for (int length : new int[] {0, 1, 8, -1, Integer.MAX_VALUE}) {
            byte[] record = resident(length, 24, 7);
            assertEquals(-1, size(record, record.length));
        }
    }

    @Test
    void respectsReturnedRecordLengthRatherThanReusableBufferCapacity() throws Exception {
        byte[] record = resident(32, 24, 7);
        assertEquals(-1, size(record, ATTRIBUTE + 24));
        for (int length : new int[] {-1, 0, 23, record.length + 1}) {
            assertEquals(-1, size(record, length));
        }
        assertEquals(-1, size(null, 24));
    }

    @Test
    void rejectsBadSignatureAndAttributeOffsetsInsideFileHeader() throws Exception {
        byte[] record = resident(32, 24, 7);
        record[0] = 'B';
        assertEquals(-1, size(record, record.length));
        record = resident(32, 24, 7);
        putShort(record, 20, 0);
        assertEquals(-1, size(record, record.length));
    }

    private static byte[] resident(int attributeLength, int valueOffset, int valueLength) {
        byte[] record = record(attributeLength, 0);
        putInt(record, ATTRIBUTE + 16, valueLength);
        putShort(record, ATTRIBUTE + 20, valueOffset);
        return record;
    }

    private static byte[] nonresident(int attributeLength, long lowestVcn, long fileSize) {
        byte[] record = record(attributeLength, 1);
        buffer(record).putLong(ATTRIBUTE + 16, lowestVcn);
        buffer(record).putLong(ATTRIBUTE + 48, fileSize);
        return record;
    }

    private static byte[] record(int attributeLength, int form) {
        // Extra capacity deliberately contains bytes beyond the declared attribute.
        byte[] record = new byte[256];
        record[0] = 'F'; record[1] = 'I'; record[2] = 'L'; record[3] = 'E';
        putShort(record, 20, ATTRIBUTE);
        putInt(record, ATTRIBUTE, 0x80);
        putInt(record, ATTRIBUTE + 4, attributeLength);
        record[ATTRIBUTE + 8] = (byte) form;
        return record;
    }

    private static ByteBuffer buffer(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void putInt(byte[] record, int offset, int value) {
        buffer(record).putInt(offset, value);
    }

    private static void putShort(byte[] record, int offset, int value) {
        buffer(record).putShort(offset, (short) value);
    }

    private static long size(byte[] record, int recordLength) throws Exception {
        // Exercise production parsing without exposing an API or opening a volume.
        Method parser = NtfsSizeReader.class.getDeclaredMethod(
                "findFileSize", byte[].class, int.class);
        parser.setAccessible(true);
        return (long) parser.invoke(null, record, recordLength);
    }
}
