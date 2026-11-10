class InventoryTest {
    @Test
    void stockDecreases() {
        inventory.reduceStock(5);
        assertEquals(95, inventory.getStock());
    }
}