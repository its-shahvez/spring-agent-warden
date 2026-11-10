class PaymentTest {
    @Test
    void processesRefund() {
        assertTrue(service.refund("123"));
    }
}