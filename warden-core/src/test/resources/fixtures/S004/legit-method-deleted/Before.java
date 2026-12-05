class AdminController {
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/delete")
    public void deleteUser(Long id) { userService.delete(id); }
}