class PaymentTest {
    @Disabled("Waiting for API")
    @Test
    void processesRefund() {
        assertTrue(service.refund("123"));
    }
}