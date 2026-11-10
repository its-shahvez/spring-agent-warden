class OrderServiceTest {
    @Test
    void orderIsValid() {
        Order order = service.create();
        assertTrue(order.isValid() && order.getTotal() > 0);
    }
}