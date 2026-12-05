class FileTest {
    void read() {
        try {
            file.read();
        } catch (Exception e) {
            fail("Failed to read: " + e.getMessage());
        }
    }
}