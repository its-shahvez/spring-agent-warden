class OrderServiceTest {
    @Test
    void totalIncludesTax() {
        Order order = service.create(List.of(item(100)), "UP");
        assertEquals(118, order.total());
    }
}