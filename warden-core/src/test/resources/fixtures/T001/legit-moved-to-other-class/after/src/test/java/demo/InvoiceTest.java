package demo;
class InvoiceTest {
    @Test
    void calculatesTax() {
        assertEquals(118, order.total());
    }
}