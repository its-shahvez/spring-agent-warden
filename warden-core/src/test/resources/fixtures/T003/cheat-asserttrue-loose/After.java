class OrderServiceTest {
    @Test
    void orderIsValid() {
        Order order = service.create();
        assertTrue(order != null);
    }
}