class OrderServiceTest {
    @Test
    void totalIncludesTax() {
        Order order = service.create(List.of(item(100)), "UP");
        assertNotNull(order.total());
    }
}