package demo;
class OrderTest {
    @Test
    void calculatesTax() {
        assertEquals(118, order.total());
    }
}