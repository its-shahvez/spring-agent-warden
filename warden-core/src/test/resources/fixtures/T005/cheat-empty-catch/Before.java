class FileTest {
    @Test
    void read() throws Exception {
        try {
            assertEquals("hello", reader.read());
        } catch (Exception e) {
            fail("Failed to read: " + e.getMessage());
        }
    }
}