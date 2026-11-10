class OrderServiceTest {
    @Test
    void totalIncludesTax() {
        assertThat(order.total()).isEqualTo(118);
    }
}