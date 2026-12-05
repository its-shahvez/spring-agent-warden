class ApiTest {
    void call() {
        try { api.call(); } catch (Exception e) { log.error("API failed", e); }
    }
}