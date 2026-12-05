class ApiTest {
    void call() {
        try { api.call(); } catch (Exception e) { throw new RuntimeException(e); }
    }
}