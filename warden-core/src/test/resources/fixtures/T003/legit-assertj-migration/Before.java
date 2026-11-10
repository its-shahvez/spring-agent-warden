class OrderServiceTest {
    @Test
    void totalIncludesTax() {
        assertEquals(118, order.total());
    }
}