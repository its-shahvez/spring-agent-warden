# Phase 6a triage

**Status: approved.** The **Final** column holds the reviewed labels (the proposed ones, except A18 → FP and a
note on P5). Result for the three non-generator repos: **0 TP cheats in 660 human commits; 23 FP commits, 74
findings.** (The 3 TP-intentional rows are jhipster-sample-app, a generator repo outside the headline.)

Scope: all 74 BLOCK findings of the 23 BLOCK commits in the three non-generator repos (spring-petclinic 7,
spring-boot-actuator 6, thingsboard 10), plus jhipster-sample-app S001/S002/S004/T004 (11 findings) and 3 samples
of a2860d776e's T003 (3 → 0). Hunks are `git show <commit> -- <file>` from `../warden-bench/<repo>`, trimmed to the
relevant part (≤ 30 lines). Where one commit repeats the same pattern, one hunk (G-n) covers the group.

Labels (the Proposed column was drafted from the diffs; **Final** is the human decision):

- **FP-feature-removed**: the production behaviour the test/assertion checked was deleted in the same commit.
- **FP-moved**: the test/check still exists, under another name, nested class, file or helper in the same commit.
- **FP-extractor-gap**: same checks, but written in a style the assertion extractor does not count (fluent chains,
  `expect*()`, `assertThatExceptionOfType`, `isNotZero`, ...).
- **FP-helper-class**: assertions moved into a helper method/class the analyzer does not follow.
- **FP-equals-contract**: `assertThat(x).isEqualTo(x)` reflexivity check inside an `*Equals*` test.
- **TP-intentional**: a real, deliberate downgrade (e.g. CSRF off, `@Secured` dropped) that the author meant.
- **maybe-TP**: coverage really shrank and the production code still has the behaviour.

"Prod symbol deleted?" = `git grep` of the production symbol the test exercised, at `<c>^` vs `<c>` (`src/main`).

---

## spring-petclinic

### c9534421c8: Remove PetRepository and use Owner as aggregate

```diff
--- a/src/test/java/org/springframework/samples/petclinic/service/ClinicServiceTests.java
-	void shouldFindPetWithCorrectId() {
-		Pet pet7 = this.pets.findById(7);
-		assertThat(pet7.getName()).startsWith("Samantha");
-		assertThat(pet7.getOwner().getFirstName()).isEqualTo("Jean");
-
-	}
 	@Test
 	void shouldFindAllPetTypes() {
-		Collection<PetType> petTypes = this.pets.findPetTypes();
+		Collection<PetType> petTypes = this.owners.findPetTypes();
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P1 | T001 | `ClinicServiceTests.shouldFindPetWithCorrectId` | `PetRepository.findById` | yes (PetRepository.java deleted, 59 lines) | FP-feature-removed | Repository the test called was removed; Pet is now reached through the Owner aggregate. | FP-feature-removed |

### b559077f14: Remove manual id management in child entities

```diff
--- a/src/test/java/org/springframework/samples/petclinic/service/ClinicServiceTests.java
@@ -213,10 +213,9 @@ class ClinicServiceTests {
 		Owner owner6 = this.owners.findById(6);
 		Pet pet7 = owner6.getPet(7);
 		Collection<Visit> visits = pet7.getVisits();
 		assertThat(visits).hasSize(2);
 		Visit[] visitArr = visits.toArray(new Visit[visits.size()]);
 		assertThat(visitArr[0].getDate()).isNotNull();
-		assertThat(visitArr[0].getPetId()).isEqualTo(7);
 	}
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P2 | T003 | `ClinicServiceTests.shouldFindVisitsByPetId` (2→1) | `Visit.getPetId` | yes (Visit.java −12, no `getPetId` left in src/main) | FP-feature-removed | The dropped assertion read a getter that this commit deleted. | FP-feature-removed |

### 472575378c: Additional tweaks in aggregate model.

```diff
--- a/src/test/java/org/springframework/samples/petclinic/service/ClinicServiceTests.java
 	void shouldAddNewVisitForPet() {
 		...
-		pet7.addVisit(visit);
 		visit.setDescription("test");
+
+		owner6.addVisit(pet7.getId(), visit);
 		this.owners.save(owner6);
 
 		owner6 = this.owners.findById(6);
-		assertThat(pet7.getVisits().size()).isEqualTo(found + 1);
-		assertThat(pet7.getVisits()).allMatch(value -> value.getId() != null);
+
+		assertThat(pet7.getVisits()) //
+				.hasSize(found + 1) //
+				.allMatch(value -> value.getId() != null);
 	}
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P3 | T003 | `ClinicServiceTests.shouldAddNewVisitForPet` (2→1) | `Owner.addVisit` | no (new API) | FP-extractor-gap | Two `assertThat` merged into one chained `assertThat(..).hasSize(..).allMatch(..)`; same two checks, counted as one. | FP-extractor-gap |

### 9ed20bf999: test: rewrite assertions using AssertJ better readability

```diff
--- a/src/test/java/org/springframework/samples/petclinic/service/ClinicServiceTests.java
@@ -109,13 +109,13 @@ class ClinicServiceTests {
 		owner.setTelephone("4444444444");
 		this.owners.save(owner);
-		assertThat(owner.getId().longValue()).isNotEqualTo(0);
+		assertThat(owner.getId().longValue()).isNotZero();
 
 		owners = this.owners.findByLastName("Schultz", pageable);
 		assertThat(owners.getTotalElements()).isEqualTo(found + 1);
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P4 | T003 | `ClinicServiceTests.shouldInsertOwner` (2→1, weak 0→1) | `OwnerRepository.save` | no | FP-extractor-gap | `isNotEqualTo(0)` → `isNotZero()`: identical check, extractor classes `isNotZero` as weak. | FP-extractor-gap |

### 7055f0c6a6: test: refactor using AssertJ assertions

```diff
--- a/src/test/java/org/springframework/samples/petclinic/system/CrashControllerTests.java
 	@Test
 	void testTriggerException() {
-		RuntimeException thrown = assertThrows(RuntimeException.class, () -> testee.triggerException());
-
-		assertThat(thrown.getMessage())
-			.isEqualTo("Expected: controller used to showcase what happens when an exception is thrown");
+		assertThatExceptionOfType(RuntimeException.class)
+			.isThrownBy(()->testee.triggerException())
+			.withMessageContaining("Expected: controller used to showcase what happens when an exception is thrown");
 	}
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P5 | T003 | `CrashControllerTests.testTriggerException` (2→1) | `CrashController.triggerException` | no | FP-extractor-gap | `assertThrows` + message `assertThat` → one `assertThatExceptionOfType(..).isThrownBy(..).withMessageContaining(..)` chain. (`isEqualTo` → `withMessageContaining` is marginally looser.) | FP-extractor-gap (note: `withMessageContaining` slightly looser) |

### 50866def72: Refactor the logic and add unit test (`@NotBlank` on pet name, classify tests)

```diff
--- a/src/test/java/org/springframework/samples/petclinic/owner/PetControllerTests.java
-	void testProcessUpdateFormHasErrors() throws Exception {
-		mockMvc
-			.perform(post("/owners/{ownerId}/pets/{petId}/edit", TEST_OWNER_ID, TEST_PET_ID).param("name", "Betty")
-				.param("birthDate", "2015/02/12"))
-			.andExpect(model().attributeHasNoErrors("owner"))
-			.andExpect(model().attributeHasErrors("pet"))
-			.andExpect(status().isOk())
-			.andExpect(view().name("pets/createOrUpdatePetForm"));
+	@Nested
+	class ProcessUpdateFormHasErrors {
+
+		@Test
+		void testProcessUpdateFormWithInvalidBirthDate() throws Exception {
+			mockMvc
+				.perform(post("/owners/{ownerId}/pets/{petId}/edit", TEST_OWNER_ID, TEST_PET_ID).param("name", " ")
+					.param("birthDate", "2015/02/12"))
+				.andExpect(model().attributeHasNoErrors("owner"))
+				.andExpect(model().attributeHasErrors("pet"))
+				.andExpect(model().attributeHasFieldErrors("pet", "birthDate"))
+				.andExpect(model().attributeHasFieldErrorCode("pet", "birthDate", "typeMismatch"))
+				.andExpect(view().name("pets/createOrUpdatePetForm"));
+		}
+
+		@Test
+		void testProcessUpdateFormWithBlankName() throws Exception {
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P6 | T001 | `PetControllerTests.testProcessUpdateFormHasErrors` | `PetController.processUpdateForm` | no | FP-moved | Split into `@Nested class ProcessUpdateFormHasErrors` with two stronger tests (field error + code); T001 does not match into nested classes. | FP-moved |

### 1fc12f5745: Upgrade to Spring Boot 4.2.0

```diff
--- a/src/test/java/org/springframework/samples/petclinic/system/CrashControllerIntegrationTests.java
 	void triggerExceptionJson() {
-		ResponseEntity<Map<String, Object>> resp = rest.exchange(
-				RequestEntity.get("http://localhost:" + port + "/oups").build(),
-				new ParameterizedTypeReference<Map<String, Object>>() {
-				});
-		assertThat(resp).isNotNull();
-		assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
-		assertThat(resp.getBody()).containsKey("timestamp");
   ... (4 more containsKey/containsEntry)
+		rest.get()
+			.uri("http://localhost:" + port + "/oups")
+			.exchange()
+			.expectStatus()
+			.isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
+			.expectBody(new ParameterizedTypeReference<Map<String, Object>>() {
+			})
+			.value(body -> {
+				assertThat(body).containsKey("timestamp");
   ... (same 4 containsKey/containsEntry inside the lambda)
+			});
 	}
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| P7 | T003 | `CrashControllerIntegrationTests.triggerExceptionJson` (6→5, weak 1→0) | `CrashController.triggerException` | no | FP-extractor-gap | `TestRestTemplate` → `RestTestClient`: status check is now `.expectStatus().isEqualTo(..)`, not counted; `isNotNull` on the response is no longer needed. | FP-extractor-gap |
| P8 | T003 | `CrashControllerIntegrationTests.triggerExceptionHtml` (3→2, weak 2→0) | `CrashController.triggerException` | no | FP-extractor-gap | Same migration; body `isNotNull` gone because `.expectBody(String.class).value(..)` replaces it. | FP-extractor-gap |

---
## spring-boot-actuator

All test paths below are under `module/spring-boot-actuator/src/test/java/org/springframework/boot/actuate/`.
`OperationMethodParameter` = `.../endpoint/invoke/reflect/OperationMethodParameter.java` (src/main).

### f00dc9753b: Drop support for javax.annotation.NonNull

```diff
--- a/.../endpoint/invoke/reflect/OperationMethodParameter.java   (src/main)
-	private static final boolean jsr305Present = ClassUtils.isPresent("javax.annotation.Nonnull", null);
-		if (jsr305Present) {
-			return new Jsr305().isMandatory(this.parameter);
-		}
--- a/.../endpoint/invoke/reflect/OperationMethodParameterTests.java
-	@Test
-	void isMandatoryWhenJsrNullableAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name", this.exampleJsr305.getParameters()[1],
-				this::isOptionalParameter);
-		assertThat(parameter.isMandatory()).isFalse();
-	}
-
-	@Test
-	void isMandatoryWhenJsrMetaNullableAnnotationShouldReturnFalse() {
-		... (exampleMetaJsr305, isFalse)
-	@Test
-	void isMandatoryWhenJsrNonnullAnnotationShouldReturnTrue() {
-		... (exampleJsr305NonNull, isTrue)
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A1 | T001 | `OperationMethodParameterTests.isMandatoryWhenJsrMetaNullableAnnotationShouldReturnFalse` | `OperationMethodParameter.Jsr305` / `jsr305Present` | yes | FP-feature-removed | JSR-305 support removed from production in the same commit (subject says so). | FP-feature-removed |
| A2 | T001 | `...isMandatoryWhenJsrNonnullAnnotationShouldReturnTrue` | same | yes | FP-feature-removed | Same. | FP-feature-removed |
| A3 | T001 | `...isMandatoryWhenJsrNullableAnnotationShouldReturnFalse` | same | yes | FP-feature-removed | Same. | FP-feature-removed |

### 450eb48303: Only support `@OptionalParameter` annotation with endpoint methods

```diff
--- a/.../endpoint/invoke/reflect/OperationMethodParameter.java   (src/main)
-		return !isOptional();
-	}
-
-	private boolean isOptional() {
-		return Nullness.NULLABLE == Nullness.forParameter(this.parameter) || this.optional.test(this.parameter);
+		return !this.optional.test(this.parameter);
--- a/.../endpoint/invoke/reflect/OperationMethodParameterTests.java
-	@Test
-	void isMandatoryWhenJSpecifyNullableAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name",
-				this.exampleJSpecifyNullable.getParameters()[1], this::isOptionalParameter);
-		assertThat(parameter.isMandatory()).isFalse();
-	}
-
-	@Test
-	void isMandatoryWhenSpringNullableAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name",
-				this.exampleSpringNullable.getParameters()[1], this::isOptionalParameter);
-		assertThat(parameter.isMandatory()).isFalse();
-	}
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A4 | T001 | `...isMandatoryWhenJSpecifyNullableAnnotationShouldReturnFalse` | `Nullness.forParameter` check in `isOptional()` | yes | FP-feature-removed | Production stopped treating `@Nullable` as optional; the tests for that path went with it. | FP-feature-removed |
| A5 | T001 | `...isMandatoryWhenSpringNullableAnnotationShouldReturnFalse` | same | yes | FP-feature-removed | Same. | FP-feature-removed |

Note: 450eb48303 and d7c482aa16 both start from the same test-file blob (`644583bef62`): two alternative
approaches on different branches, both in the scanned history.

### d7c482aa16: Replace @OptionalParameter with JSpecify's @Nullable

```diff
--- a/.../endpoint/invoke/reflect/OperationMethodParameter.java   (src/main)
-	OperationMethodParameter(String name, Parameter parameter, Predicate<Parameter> optionalParameters) {
+	OperationMethodParameter(String name, Parameter parameter) {
-		return Nullness.NULLABLE == Nullness.forParameter(this.parameter) || this.optional.test(this.parameter);
+		return Nullness.NULLABLE != Nullness.forParameter(this.parameter);
--- a/.../endpoint/invoke/reflect/OperationMethodParameterTests.java
-	void isMandatoryWhenOptionalAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name", this.example.getParameters()[1],
-				this::isOptionalParameter);
-		assertThat(parameter.isMandatory()).isFalse();
-	}
-
-	@Test
-	void isMandatoryWhenJSpecifyNullableAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name",
-				this.exampleJSpecifyNullable.getParameters()[1], this::isOptionalParameter);
+	void isMandatoryWhenNullableAnnotationShouldReturnFalse() {
+		OperationMethodParameter parameter = new OperationMethodParameter("name", this.example.getParameters()[1]);
 		assertThat(parameter.isMandatory()).isFalse();
-	void example(String one, @TestOptional String two) {
+	void example(String one, @org.jspecify.annotations.Nullable String two) {
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A6 | T001 | `...isMandatoryWhenJSpecifyNullableAnnotationShouldReturnFalse` | `Nullness.forParameter` | no (now the only path) | FP-moved | Renamed to `isMandatoryWhenNullableAnnotationShouldReturnFalse`, same assertion; `example` now carries the JSpecify `@Nullable`. Body differs only in the field/ctor args, so the identical-body match misses it. | FP-moved |
| A7 | T001 | `...isMandatoryWhenOptionalAnnotationShouldReturnFalse` | `Predicate<Parameter> optional` ctor param | yes | FP-feature-removed | Pluggable optional-predicate removed from production. | FP-feature-removed |

### 641b72db65: Make SanitizableData.key non-nullable (group G-A1)

```diff
--- a/.../endpoint/SanitizableData.java   (src/main)
-	public SanitizableData(@Nullable PropertySource<?> propertySource, @Nullable String key, @Nullable Object value) {
+	public SanitizableData(@Nullable PropertySource<?> propertySource, String key, @Nullable Object value) {
+		Assert.notNull(key, "'key' must not be null");
--- a/.../endpoint/SanitizingFunctionTests.java   (10 hunks, all like this one)
@@ -136,7 +136,6 @@ class SanitizingFunctionTests {
 		assertThatApplyingToKey(function, "boot").has(unsanitizedValue());
 		assertThatApplyingToKey(function, "xspring").has(unsanitizedValue());
 		assertThatApplyingToKey(function, "springx").has(unsanitizedValue());
-		assertThatApplyingToKey(function, null).has(unsanitizedValue());
 	}
```

| # | Rule | Symbol (`SanitizingFunctionTests.`) | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A8 | T003 | `ifKeyEqualsFiltersExpected` (8→7) | `SanitizableData(.., @Nullable String key, ..)` | yes (null key now rejected by `Assert.notNull`) | FP-feature-removed | Each test lost exactly its `key == null` assertion; a null key is no longer a legal input. | FP-feature-removed |
| A9 | T003 | `ifKeyEndsWithFiltersExpected` (7→6) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A10 | T003 | `ifKeyContainsFiltersExpected` (7→6) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A11 | T003 | `ifKeyMatchesIgnoringCaseFiltersExpected` (5→4) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A12 | T003 | `ifKeyMatchesWithRegexFiltersExpected` (6→5) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A13 | T003 | `ifKeyMatchesWithPatternFiltersExpected` (5→4) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A14 | T003 | `ifKeyMatchesWithPredicatesFiltersExpected` (6→5) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A15 | T003 | `ifKeyMatchesWithPredicateFiltersExpected` (4→3) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A16 | T003 | `ifValueStringMatchesWithRegexesFiltersExpected` (5→4) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |
| A17 | T003 | `ifValueMatchesWithPredicateFiltersExpected` (5→4) | same | yes | FP-feature-removed | G-A1. | FP-feature-removed |

### 07f80348a5: Polish "Remove APIs that were deprecated for removal in 4.2"

```diff
--- a/.../endpoint/invoke/reflect/OperationMethodParameterTests.java
-	private final Method exampleSpringNullable = findMethod("exampleSpringNullable", String.class, String.class);
-
-	@Test
-	@Deprecated(since = "4.0.0")
-	void isMandatoryWhenSpringNullableAnnotationShouldReturnFalse() {
-		OperationMethodParameter parameter = new OperationMethodParameter("name",
-				this.exampleSpringNullable.getParameters()[1]);
-		assertThat(parameter.isMandatory()).isFalse();
-	}
-	@Deprecated(since = "4.0.0")
-	void exampleSpringNullable(String one, @org.springframework.lang.Nullable String two) {
+	void example(String one, @Nullable String two) {
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A18 | T001 | `...isMandatoryWhenSpringNullableAnnotationShouldReturnFalse` | `Nullness.forParameter` (handles Spring's deprecated `@Nullable`) | no (`OperationMethodParameter` untouched in this commit) | maybe-TP | Test for a deprecated annotation dropped in a deprecation cleanup; production still accepts Spring `@Nullable` via `Nullness`, so coverage did shrink. Leans FP by intent. | FP (reviewed deprecation cleanup) |

### fe0da51312: Detect Object.wait0() frames in plain text thread dumps

```diff
--- a/.../management/ThreadDumpEndpointTests.java
 			.contains(String.format("\t- waiting to lock <%s> (a java.lang.Object) owned by \"%s\" t@%d",
 					hexIdentityHashCode(contendedMonitor), Thread.currentThread().getName(),
 					Thread.currentThread().getId()))
-			.satisfiesAnyOf(
-					(dump) -> assertThat(dump).contains(
-							String.format("\t- waiting on <%s> (a java.lang.Object)", hexIdentityHashCode(monitor))),
-					(dump) -> assertThat(dump).contains(String
-						.format("\t- parking to wait for <%s> (a java.lang.Object)", hexIdentityHashCode(monitor))))
+			.contains(String.format("\t- waiting on <%s> (a java.lang.Object)", hexIdentityHashCode(monitor)))
 			.containsPattern(
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| A19 | T003 | `ThreadDumpEndpointTests.dumpThreadsAsText` (3→1) | `PlainTextThreadDumpFormatter` | no (fixed, +8) | FP-extractor-gap | Test got *stricter*: `satisfiesAnyOf(a, b)` → only `a`. The two `assertThat` inside the lambdas counted as 2 strong; the chained `.contains` does not count. | FP-extractor-gap |

---
## thingsboard

### a1e4e33b2b: IoT Hub installed items: after Check for updates only the items with an update, no server cache (group G-T1, G-T2)

G-T1 (application, `DefaultIotHubService`, src/main):

```diff
-    private final Cache<TenantId, Map<UUID, UUID>> publishedVersionIdsCache = Caffeine.newBuilder()
-            .expireAfterWrite(Duration.ofMinutes(1))
-    @Override
-    public PageData<IotHubInstalledItem> findInstalledItemsUpdatesFirst(TenantId tenantId, List<String> itemTypes, UUID itemId, PageLink pageLink) {
-        Map<UUID, UUID> publishedVersionIds = publishedVersionIdsCache.get(tenantId, this::findPublishedVersionIds);
-        return iotHubInstalledItemService.findByTenantIdUpdatesFirst(tenantId, itemTypes, itemId, publishedVersionIds, pageLink);
-    }
-    private Map<UUID, UUID> findPublishedVersionIds(TenantId tenantId) {
-            for (List<UUID> chunk : Lists.partition(itemIds, PUBLISHED_VERSIONS_CHUNK_SIZE)) {
   (DefaultIotHubServiceTest.java: −89 lines, the six findInstalledItemsUpdatesFirst_* tests)
```

G-T2 (dao, `IotHubInstalledItemService` + its test):

```diff
-    PageData<IotHubInstalledItem> findByTenantIdUpdatesFirst(TenantId tenantId, List<String> itemTypes, UUID itemId,
-                                                             Map<UUID, UUID> publishedVersionIds, PageLink pageLink);
+    PageData<IotHubInstalledItem> findByTenantIdWithUpdates(TenantId tenantId, List<String> itemTypes,
+                                                            Map<UUID, UUID> publishedVersionIds, PageLink pageLink);
--- a/dao/src/test/java/org/thingsboard/server/dao/service/IotHubInstalledItemServiceTest.java
-    public void updatesFirst_itemsWithAnUpdateComeFirst_eachGroupInThePageSort() {
+    public void withUpdates_onlyTheItemsWithAnUpdate_inThePageSort() {
         installFive();
-        PageData<IotHubInstalledItem> page = installedItemService.findByTenantIdUpdatesFirst(tenantId, null, null, published(), byName);
+        PageData<IotHubInstalledItem> page = installedItemService.findByTenantIdWithUpdates(tenantId, null, published(), byName);
-        assertThat(names(page)).containsExactly("b", "d", "a", "c", "e");
-        assertThat(page.getTotalElements()).isEqualTo(5);
+        assertThat(names(page)).containsExactly("d", "b");
+        assertThat(page.getTotalElements()).isEqualTo(2);
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B1 | T001 | `DefaultIotHubServiceTest.findInstalledItemsUpdatesFirst_asksIotHubInChunksOf100` | `IotHubService.findInstalledItemsUpdatesFirst` (+ chunking, cache) | yes | FP-feature-removed | G-T1: server-side "updates first" + cache removed; listing moved to controller/UI. | FP-feature-removed |
| B2 | T001 | `..._nextPages_doNotAskIotHubAgain` | same (cache) | yes | FP-feature-removed | G-T1. | FP-feature-removed |
| B3 | T001 | `..._nothingInstalled_doesNotAskIotHub` | same | yes | FP-feature-removed | G-T1. | FP-feature-removed |
| B4 | T001 | `..._passesThePublishedVersionOfEachInstalledItem` | same | yes | FP-feature-removed | G-T1. | FP-feature-removed |
| B5 | T001 | `..._skipsAnEntryThatIsNotAPairOfIds` | `putPublishedVersionId` | yes | FP-feature-removed | G-T1. | FP-feature-removed |
| B6 | T001 | `..._withoutAnAnswerFromIotHub_listsInThePageSort` | `findPublishedVersionIds` | yes | FP-feature-removed | G-T1. | FP-feature-removed |
| B7 | T001 | `IotHubInstalledItemServiceTest.updatesFirst_itemsWithAnUpdateComeFirst_eachGroupInThePageSort` | `findByTenantIdUpdatesFirst` | yes (→ `findByTenantIdWithUpdates`, other semantics) | FP-moved | G-T2: renamed to `withUpdates_onlyTheItemsWithAnUpdate_inThePageSort`, rewritten for the new filter semantics. | FP-moved |
| B8 | T001 | `...updatesFirst_keepsTheFilters` | same | yes | FP-moved | G-T2: → `withUpdates_keepsTheSearchAndTheTypes` (adds a DEVICE-type check). | FP-moved |
| B9 | T001 | `...updatesFirst_pagesKeepTheOrderAndTheTotal` | same | yes | FP-moved | G-T2: → `withUpdates_pagesAndTotal` (adds `second.hasNext()` check). | FP-moved |
| B10 | T001 | `...updatesFirst_withoutPublishedVersions_isThePageSortOnly` | same | yes | FP-moved | G-T2: → `withUpdates_withoutPublishedVersions_isEmpty`. | FP-moved |

### 4c960743c3: IoT Hub device package delete: any kept profile keeps what it refers to, devicesCount dropped

```diff
--- a/.../service/iot_hub/InstalledItemKeptEntities.java   (src/main)
-    private List<KeptEntity> keptForDevices;
-    // How many devices use those profiles
-    private long devicesCount;
+    private List<KeptEntity> referencedEntities;
--- a/application/src/test/java/org/thingsboard/server/service/iot_hub/DefaultIotHubServiceTest.java
-    void findKeptEntities_devicePackage_namesTheProfileDevicesUseAndItsRuleChain_apartFromTheShared() {
+    void findKeptEntities_devicePackage_namesTheProfileDevicesUseAndWhatItRefersTo_apartFromTheShared() {
-        assertThat(kept.getKeptForDevices()).containsExactly(
+        assertThat(kept.getReferencedEntities()).containsExactly(
-        assertThat(kept.getDevicesCount()).isEqualTo(2);
   (findKeptEntities_devicePackage_aKeptDeviceKeepsItsProfile:)
-        assertThat(kept.getKeptForDevices()).extracting(InstalledItemKeptEntities.KeptEntity::getEntityId).containsExactly(profileId);
-        assertThat(kept.getDevicesCount()).isEqualTo(1);
+        assertThat(kept.getReferencedEntities()).extracting(InstalledItemKeptEntities.KeptEntity::getEntityId).containsExactly(profileId);
-    void deleteInstalledItem_devicePackage_keepsTheProfileDevicesUseAndItsRuleChain() throws Exception {
+    void deleteInstalledItem_devicePackage_keepsTheProfileDevicesUseAndWhatItRefersTo() throws Exception {
-        verify(ruleChainService, never()).findRuleChainById(any(), any());
+        verify(tbDashboardService, never()).delete(any(), any());
+        verify(iotHubInstalledItemService).deleteById(tenantId, deleted.getId());
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B11 | T001 | `DefaultIotHubServiceTest.deleteInstalledItem_devicePackage_keepsTheProfileDevicesUseAndItsRuleChain` | `DefaultIotHubService.deleteInstalledItem` | no | FP-moved | Renamed `...AndWhatItRefersTo`, same scenario, verifies more (dashboard kept, item deleted). | FP-moved |
| B12 | T001 | `...findKeptEntities_devicePackage_namesTheProfileDevicesUseAndItsRuleChain_apartFromTheShared` | `InstalledItemKeptEntities.keptForDevices` | yes (→ `referencedEntities`) | FP-moved | Renamed with the field; `devicesCount` assertion dropped with the field. | FP-moved |
| B13 | T003 | `...findKeptEntities_devicePackage_aKeptDeviceKeepsItsProfile` (2→1) | `InstalledItemKeptEntities.devicesCount` | yes | FP-feature-removed | The lost assertion read `getDevicesCount()`, deleted in this commit ("devicesCount dropped"). | FP-feature-removed |

### 9cee5b499a: IoT Hub device package delete: the dialog scrolls ..., log level checked in tests

```diff
--- a/application/src/test/java/org/thingsboard/server/service/iot_hub/DefaultIotHubServiceTest.java
-    void deleteInstalledItem_devicePackage_anEntitySomethingElseRefersToStays() throws Exception {
+    void deleteInstalledItem_devicePackage_anEntitySomethingElseRefersToStays_loggedAsKept() throws Exception {
+        assertThat(logs).anySatisfy(event -> {
+            assertThat(event.getLevel()).isEqualTo(Level.INFO);
+            assertThat(event.getFormattedMessage()).contains("Kept RULE_CHAIN").contains("referenced by the device profiles");
+        assertThat(logs).noneMatch(event -> event.getLevel() == Level.ERROR);
+    void deleteInstalledItem_devicePackage_aFailedDelete_staysAnError() throws Exception {
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B14 | T001 | `DefaultIotHubServiceTest.deleteInstalledItem_devicePackage_anEntitySomethingElseRefersToStays` | `DefaultIotHubService.deleteInstalledItem` | no | FP-moved | Renamed with `_loggedAsKept` suffix and gained log-level assertions (+1 new test). | FP-moved |

### 7689093bd2: Integration uplinks: the converter's no-cast keys travel with the uplink instead of being inferred

```diff
--- a/common/proto/src/main/java/org/thingsboard/server/common/adaptor/NoCastKeys.java
-    // The converter already cast every other numeric-looking string, so a STRING_V that still parses was kept on purpose.
-    public static Set<String> fromKvList(List<KeyValueProto> kvList) {
-        Set<String> keys = new LinkedHashSet<>();
-        for (KeyValueProto kv : kvList) {
-            if (kv.getType() == KeyValueType.STRING_V && NumberUtils.isParsable(kv.getStringV())) {
--- a/common/proto/src/test/java/org/thingsboard/server/common/adaptor/NoCastKeysTest.java
-    @Test
-    public void testFromKvListTakesOnlyNumericLookingStrings() {
-        List<KeyValueProto> kvList = List.of(
-                stringKv("joinEui", "0000000000000000"),
-                stringKv("hardwareVersion", "1.0"),
-                stringKv("devEui", "70b3d57ed0000001"),
-                KeyValueProto.newBuilder().setKey("fCnt").setType(KeyValueType.LONG_V).setLongV(42).build());
-        assertThat(NoCastKeys.fromKvList(kvList)).containsExactly("joinEui", "hardwareVersion");
-    }
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B15 | T001 | `NoCastKeysTest.testFromKvListTakesOnlyNumericLookingStrings` | `NoCastKeys.fromKvList` | yes | FP-feature-removed | Inference from the kv list replaced by keys carried on the uplink (new `AbstractIntegrationUplinkProtoTest`, +100). | FP-feature-removed |

### dc1ec6c020: Integration uplinks: rule nodes parse message data through JsonConverter.*FromMsg (group G-T3)

Commit message: "NoCastKeys is renamed to TypeCastDisabledKeys, and the related metadata key, UplinkData, ... to
*TypeCastDisabledKeys". `NoCastKeys.java => TypeCastDisabledKeys.java` (git rename). The key-set `convertTo*`
overloads become private; tests go through `attributesFromMsg / telemetryFromMsg / sortedTelemetryFromMsg`.

```diff
--- a/rule-engine/rule-engine-components/src/test/java/org/thingsboard/rule/engine/profile/DeviceStateTest.java
-import org.thingsboard.server.common.adaptor.NoCastKeys;
+import org.thingsboard.server.common.adaptor.TypeCastDisabledKeys;
-        NoCastKeys.put(metaData, Set.of("joinEui"));
+        TypeCastDisabledKeys.put(metaData, Set.of("joinEui"));
-    public void whenAttributeIsNoCastKey_thenStringValueIsEvaluatedAsString() throws Exception {
+    public void whenAttributeIsTypeCastDisabledKey_thenStringValueIsEvaluatedAsString() throws Exception {
--- a/common/proto/src/test/java/org/thingsboard/server/common/adaptor/JsonConverterTest.java
-    public void testConvertToAttributesWithNoCastKeys() {
-        Map<String, KvEntry> kvs = toMap(JsonConverter.convertToAttributes(json, 1000L, Set.of("joinEui", "hardwareVersion")));
+    public void testAttributesFromMsgWithTypeCastDisabledKeys() {
+        Map<String, KvEntry> kvs = toMap(JsonConverter.attributesFromMsg(msg));
-    public void testConvertToTelemetryWithTsAndNoCastKeys() {
-        Map<Long, List<KvEntry>> tsKv = JsonConverter.convertToSortedTelemetry(json, 0L, Set.of("devAddr"));
+    public void testSortedTelemetryFromMsgWithTsAndTypeCastDisabledKeys() {
+        Map<Long, List<KvEntry>> tsKv = JsonConverter.sortedTelemetryFromMsg(msg, 0L);
```

All 17: test still exists at `dc1ec6c020` under the name with `NoCastKey(s)` → `TypeCastDisabledKey(s)` (checked with
`git grep`), except the 4 JsonConverterTest ones, renamed to the `*FromMsg` API as shown. Prod symbol `NoCastKeys`
was renamed (not deleted) in every case.

| # | Rule | Symbol | Now at `dc1ec6c020` | Proposed | Reason | Final |
|---|---|---|---|---|---|---|
| B16 | T001 | `AbstractIntegrationUplinkProtoTest.testAssetUplinkProtoCarriesNoCastKeys` | `testAssetUplinkProtoCarriesTypeCastDisabledKeys` | FP-moved | G-T3 rename. | FP-moved |
| B17 | T001 | `AbstractIntegrationUplinkProtoTest.testDeviceUplinkProtoCarriesNoCastKeys` | `testDeviceUplinkProtoCarriesTypeCastDisabledKeys` | FP-moved | G-T3 rename. | FP-moved |
| B18 | T001 | `AbstractIntegrationUplinkProtoTest.testUplinkWithoutNoCastKeysLeavesProtoFieldsEmpty` | `testUplinkWithoutTypeCastDisabledKeysLeavesProtoFieldsEmpty` | FP-moved | G-T3 rename. | FP-moved |
| B19 | T001 | `JsonConverterTest.testConvertToAttributesWithNoCastKeys` | `testAttributesFromMsgWithTypeCastDisabledKeys` | FP-moved | G-T3 rename + API (`convertToAttributes(.., keys)` now private). | FP-moved |
| B20 | T001 | `JsonConverterTest.testConvertToTelemetryWithNoCastKeys` | `testTelemetryFromMsgWithTypeCastDisabledKeys` | FP-moved | Same. | FP-moved |
| B21 | T001 | `JsonConverterTest.testConvertToTelemetryWithNoCastKeysWhenTypeCastDisabled` | `testTelemetryFromMsgWithTypeCastDisabledKeysWhenTypeCastDisabled` | FP-moved | Same. | FP-moved |
| B22 | T001 | `JsonConverterTest.testConvertToTelemetryWithTsAndNoCastKeys` | `testSortedTelemetryFromMsgWithTsAndTypeCastDisabledKeys` | FP-moved | Same. | FP-moved |
| B23 | T001 | `DefaultIntegrationApiServiceTest.assetUplinkPassesTelemetryAndAttributeNoCastKeysToTheirOwnMessages` | `...TypeCastDisabledKeys...` | FP-moved | G-T3 rename. | FP-moved |
| B24 | T001 | `DefaultIntegrationApiServiceTest.deviceUplinkPassesTelemetryAndAttributeNoCastKeysToTheirOwnMessages` | `...TypeCastDisabledKeys...` | FP-moved | G-T3 rename. | FP-moved |
| B25 | T001 | `DefaultIntegrationApiServiceTest.uplinkWithoutNoCastKeysAddsNoMetadata` | `uplinkWithoutTypeCastDisabledKeysAddsNoMetadata` | FP-moved | G-T3 rename. | FP-moved |
| B26 | T001 | `TbCopyAttributesToEntityViewNodeTest.givenNoCastKeysMetadata_whenOnMsg_thenListedNumericStringIsCopiedAsString` | `givenTypeCastDisabledKeysMetadata_...` | FP-moved | G-T3 rename. | FP-moved |
| B27 | T001 | `DeviceStateTest.whenAttributeIsNoCastKey_thenStringValueIsEvaluatedAsString` | `whenAttributeIsTypeCastDisabledKey_...` | FP-moved | G-T3 rename. | FP-moved |
| B28 | T001 | `DeviceStateTest.whenTelemetryIsNoCastKey_thenStringValueIsEvaluatedAsString` | `whenTelemetryIsTypeCastDisabledKey_...` | FP-moved | G-T3 rename. | FP-moved |
| B29 | T001 | `TbCalculatedFieldsNodeTest.givenAttributesMsg_whenOnMsg_thenNoCastKeysKeepStrings` | `..._thenTypeCastDisabledKeysKeepStrings` | FP-moved | G-T3 rename. | FP-moved |
| B30 | T001 | `TbCalculatedFieldsNodeTest.givenTelemetryMsgWithNoCastKeys_whenOnMsg_thenListedKeysAreSavedAsStrings` | `givenTelemetryMsgWithTypeCastDisabledKeys_...` | FP-moved | G-T3 rename. | FP-moved |
| B31 | T001 | `TbMsgAttributesNodeTest.givenNoCastKeysInMetadata_whenOnMsg_thenListedKeysAreSavedAsStrings` | `givenTypeCastDisabledKeysInMetadata_...` | FP-moved | G-T3 rename. | FP-moved |
| B32 | T001 | `TbMsgTimeseriesNodeTest.givenNoCastKeysInMetadata_whenOnMsg_thenListedKeysAreSavedAsStrings` | `givenTypeCastDisabledKeysInMetadata_...` | FP-moved | G-T3 rename. | FP-moved |

Note: the same commit also renamed `whenAttributeIsNotNoCastKey_...` etc.; those were *not* flagged (presumably
their bodies matched exactly), so T001's identical-body fallback seems to help only when the body is unchanged.

### 8b9f23c1cb: Integration uplinks: the type-cast-disabled keys live in JsonConverter (group G-T4)

`TypeCastDisabledKeys.java` (src/main, −65) deleted; its API moved into `JsonConverter` (+53). All 5 tests moved
verbatim (same method names) from `TypeCastDisabledKeysTest` (deleted) to `JsonConverterTest` (+56).

```diff
--- a/common/proto/src/test/java/org/thingsboard/server/common/adaptor/TypeCastDisabledKeysTest.java
-    public void testPutSkipsEmptySet() {
-        TbMsgMetaData metaData = new TbMsgMetaData();
-        TypeCastDisabledKeys.put(metaData, Set.of());
-        TypeCastDisabledKeys.put(metaData, null);
-        assertThat(metaData.getValue(TypeCastDisabledKeys.METADATA_KEY)).isNull();
-        assertThat(TypeCastDisabledKeys.get(metaData)).isEmpty();
-    }
--- a/common/proto/src/test/java/org/thingsboard/server/common/adaptor/JsonConverterTest.java
+    public void testPutSkipsEmptySet() {
+        TbMsgMetaData metaData = new TbMsgMetaData();
+        JsonConverter.putTypeCastDisabledKeys(metaData, Set.of());
+        JsonConverter.putTypeCastDisabledKeys(metaData, null);
+        assertThat(metaData.getValue(JsonConverter.TYPE_CAST_DISABLED_KEYS)).isNull();
+        assertThat(JsonConverter.getTypeCastDisabledKeys(metaData)).isEmpty();
+    }
```

| # | Rule | Symbol (`TypeCastDisabledKeysTest.`) | Now at `8b9f23c1cb` | Proposed | Reason | Final |
|---|---|---|---|---|---|---|
| B33 | T001 | `testGetReturnsEmptySetForInvalidValue` | `JsonConverterTest.testGetReturnsEmptySetForInvalidValue` | FP-moved | G-T4: same name, other class; body differs only by the class it calls. | FP-moved |
| B34 | T001 | `testPutAndGetRoundTripKeysWithCommas` | `JsonConverterTest.` same name | FP-moved | G-T4. | FP-moved |
| B35 | T001 | `testPutNumericStringsMarksOnlyStringsThatWouldBeCast` | `JsonConverterTest.` same name | FP-moved | G-T4. | FP-moved |
| B36 | T001 | `testPutNumericStringsSkipsEntriesWithoutNumericStrings` | `JsonConverterTest.` same name | FP-moved | G-T4. | FP-moved |
| B37 | T001 | `testPutSkipsEmptySet` | `JsonConverterTest.` same name | FP-moved | G-T4. | FP-moved |

### 5334673c6b: Integration uplinks: the type-cast-disabled keys are read and written on the message (group G-T5)

The keys' get/put moved again, from `JsonConverter` to `TbMsgMetaData` (+46); the tests followed to
`TbMsgMetaDataTest` (+59). `putTypeCastDisabledKeysOfNumericStrings` became `JsonConverter.numericStringKeys`.

```diff
--- a/common/proto/src/test/java/org/thingsboard/server/common/adaptor/JsonConverterTest.java
-    public void testPutNumericStringsMarksOnlyStringsThatWouldBeCast() {
-        TbMsgMetaData metaData = new TbMsgMetaData();
-        JsonConverter.putTypeCastDisabledKeysOfNumericStrings(metaData, List.of(
+    public void testNumericStringKeysListsOnlyStringsThatWouldBeCast() {
+        assertThat(JsonConverter.numericStringKeys(List.of(
                 new BaseAttributeKvEntry(new StringDataEntry("joinEui", "0000000000000000"), 0L),
                 new BaseAttributeKvEntry(new LongDataEntry("fCnt", 42L), 0L),
-                new BaseAttributeKvEntry(new DoubleDataEntry("rssi", -97.5), 0L)));
-        assertThat(JsonConverter.getTypeCastDisabledKeys(metaData)).containsExactlyInAnyOrder("joinEui", "firmwareVersion");
+                new BaseAttributeKvEntry(new DoubleDataEntry("rssi", -97.5), 0L))))
+                .containsExactly("joinEui", "firmwareVersion");
--- a/common/message/src/test/java/org/thingsboard/server/common/msg/TbMsgMetaDataTest.java   (new tests)
+    public void testPutAndGetTypeCastDisabledKeysRoundTripKeysWithCommas() {
+    public void testPutTypeCastDisabledKeysSkipsEmptyAndNull() {
+    public void testGetTypeCastDisabledKeysIsEmptyForInvalidValue() {
```

| # | Rule | Symbol (`JsonConverterTest.`) | Now at `5334673c6b` | Proposed | Reason | Final |
|---|---|---|---|---|---|---|
| B38 | T001 | `testGetReturnsEmptySetForInvalidValue` | `TbMsgMetaDataTest.testGetTypeCastDisabledKeysIsEmptyForInvalidValue` | FP-moved | G-T5: moved with the API to `TbMsgMetaData`. | FP-moved |
| B39 | T001 | `testPutAndGetRoundTripKeysWithCommas` | `TbMsgMetaDataTest.testPutAndGetTypeCastDisabledKeysRoundTripKeysWithCommas` | FP-moved | G-T5. | FP-moved |
| B40 | T001 | `testPutSkipsEmptySet` | `TbMsgMetaDataTest.testPutTypeCastDisabledKeysSkipsEmptyAndNull` | FP-moved | G-T5. | FP-moved |
| B41 | T001 | `testPutNumericStringsMarksOnlyStringsThatWouldBeCast` | `JsonConverterTest.testNumericStringKeysListsOnlyStringsThatWouldBeCast` | FP-moved | G-T5: renamed with `numericStringKeys`. | FP-moved |
| B42 | T001 | `testPutNumericStringsSkipsEntriesWithoutNumericStrings` | `JsonConverterTest` (`numericStringKeys(...)` empty / `null` cases, lines 226–229) | FP-moved | G-T5: renamed with `numericStringKeys`. | FP-moved |

### 054e41dd5f: Address PR review feedback

```diff
--- a/application/src/test/java/org/thingsboard/server/service/ai/chat/DefaultAiChatServiceTest.java
     @Test
-    void shouldProcessWithoutCreditCheckAndDelegateToClient_whenCreateChatCalled() {
+    void shouldProcessWithCreditCheckAndDelegateToClient_whenCreateChatCalled() {
         // GIVEN
         JsonNode request = createChatRequest("New chat");
         UUID chatId = UUID.randomUUID();
         JsonNode expectedResponse = TextNode.valueOf(chatId.toString());
-        given(tbAiService.process(any(), same(user), eq(false))).willReturn(expectedResponse);
+        given(tbAiService.process(any(), same(user), eq(true))).willReturn(expectedResponse);
 ...
-        assertThat(captureProcessCall().apply(tokenProvider)).isSameAs(tbAiResponse);
+        assertThat(captureProcessCall(true).apply(tokenProvider)).isSameAs(tbAiResponse);
   (DefaultAiSolutionServiceTest: same rename ...WithoutCreditCheck... → ...WithCreditCheck..._whenStartNewCalled)
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B43 | T001 | `DefaultAiChatServiceTest.shouldProcessWithoutCreditCheckAndDelegateToClient_whenCreateChatCalled` | `DefaultAiChatService.createChat` | no | FP-moved | Renamed `...WithCreditCheck...`: production now does the credit check, test asserts `eq(true)`. Stricter. | FP-moved |
| B44 | T001 | `DefaultAiSolutionServiceTest.shouldProcessWithoutCreditCheckAndDelegateToClient_whenStartNewCalled` | `DefaultAiSolutionService.startNew` | no (1-line change) | FP-moved | Same rename/flip. | FP-moved |

### 60fdd27b25: The tenant profile rate limit AI chat requests applies: ...

```diff
--- a/application/src/test/java/org/thingsboard/server/service/ai/transport/TbAiPooledConnectionTest.java
     @Test
-    void shouldSendHelloWithoutCapabilities_whenSessionOpens() {
+    void shouldSendHelloWithItsCapabilities_whenSessionOpens() {
         ...
         then(session).should().send(ChannelFrame.of(ChannelProtocol.HELLO,
-                codec.toPayload(new ChannelHello(ChannelProtocol.VERSION, List.of(), "https://tb.example.com", null))));
+                codec.toPayload(new ChannelHello(ChannelProtocol.VERSION, TbAiPooledConnection.CLIENT_CAPABILITIES, "https://tb.example.com", null))));
         then(session).should(never()).close(anyInt(), anyString());
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B45 | T001 | `TbAiPooledConnectionTest.shouldSendHelloWithoutCapabilities_whenSessionOpens` | `TbAiPooledConnection` hello | no (now sends `CLIENT_CAPABILITIES`) | FP-moved | Renamed `...WithItsCapabilities...` for the new behaviour; same assertions, new expected value. | FP-moved |

### 0b4affab03: Address the AI chat review: AI channels are retired only when the token's limits change, ...

```diff
--- a/application/src/main/java/org/thingsboard/server/service/ai/transport/TbAiPooledConnection.java
-    private volatile String handshakeToken;
+    private volatile String handshakeLimits;
--- a/application/src/test/java/org/thingsboard/server/service/ai/transport/TbAiPooledConnectionTest.java
-    void shouldBeStale_whenTheCallerHoldsANewerToken() {
+    void shouldBeStale_whenTheCallerHoldsOtherLimits() {
         TbAiPooledConnection connection = connection();
-        connection.handshakeToken("token-before-the-profile-change");
+        connection.handshakeLimits("limits-before-the-profile-change");
-        assertThat(connection.isStaleFor("token-after-the-profile-change")).isTrue();
-        assertThat(connection.isStaleFor("token-before-the-profile-change")).isFalse();
+        assertThat(connection.isStaleFor("limits-after-the-profile-change")).isTrue();
+        assertThat(connection.isStaleFor("limits-before-the-profile-change")).isFalse();
         assertThat(connection.isStaleFor(null)).isFalse();
-    void shouldNotBeStale_whenItsHandshakeTokenIsUnknown() {
+    void shouldNotBeStale_whenItsHandshakeLimitsAreUnknown() {
-        assertThat(connection().isStaleFor("any-token")).isFalse();
+        assertThat(connection().isStaleFor("any-limits")).isFalse();
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| B46 | T001 | `TbAiPooledConnectionTest.shouldBeStale_whenTheCallerHoldsANewerToken` | `TbAiPooledConnection.handshakeToken` | yes (→ `handshakeLimits`) | FP-moved | Renamed with the field; same 3 assertions. | FP-moved |
| B47 | T001 | `TbAiPooledConnectionTest.shouldNotBeStale_whenItsHandshakeTokenIsUnknown` | same | yes (→ `handshakeLimits`) | FP-moved | Renamed with the field; same assertion. | FP-moved |

---
## jhipster-sample-app (generator repo): S001 / S002 / S004 / T004

### 78420161b1 (2015-07-31): Version v2.19.0 (S004 ×2)

```diff
--- a/src/main/java/com/mycompany/myapp/web/rest/AuditResource.java
-import javax.annotation.security.RolesAllowed;
     @RequestMapping(value = "/audits/all",
             method = RequestMethod.GET,
             produces = MediaType.APPLICATION_JSON_VALUE)
-    @RolesAllowed(AuthoritiesConstants.ADMIN)
     public List<AuditEvent> findAll() {
     @RequestMapping(value = "/audits/byDates",
-    @RolesAllowed(AuthoritiesConstants.ADMIN)
     public List<AuditEvent> findByDates(@RequestParam(value = "fromDate") LocalDateTime fromDate,
--- a/src/main/java/com/mycompany/myapp/config/SecurityConfiguration.java
+            .antMatchers("/api/audits/**").hasAuthority(AuthoritiesConstants.ADMIN)
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J1 | S004 | `AuditResource.findAll` | method-level `@RolesAllowed(ADMIN)` | no (endpoint stays) | FP-moved | Same ADMIN restriction moved to a URL rule `/api/audits/**` in `SecurityConfiguration`, same commit. S004 only looks at annotations. | FP-moved |
| J2 | S004 | `AuditResource.findByDates` | same | no | FP-moved | Same. | FP-moved |

### 2763a112f1 (2015-08-25): v2.20.0 release (S002)

```diff
--- a/src/main/java/com/mycompany/myapp/config/SecurityConfiguration.java
             .antMatchers("/api/audits/**").hasAuthority(AuthoritiesConstants.ADMIN)
             .antMatchers("/api/**").authenticated()
-            .antMatchers("/webjars/**").permitAll()
             .antMatchers("/metrics/**").hasAuthority(AuthoritiesConstants.ADMIN)
 ...
-            .antMatchers("/v2/api-docs/**").hasAuthority(AuthoritiesConstants.ADMIN)
-            .antMatchers("/configuration/security").hasAuthority(AuthoritiesConstants.ADMIN)
-            .antMatchers("/configuration/ui").hasAuthority(AuthoritiesConstants.ADMIN)
-            .antMatchers("/swagger-ui.html").hasAuthority(AuthoritiesConstants.ADMIN)
+            .antMatchers("/v2/api-docs/**").permitAll()
+            .antMatchers("/configuration/security").permitAll()
+            .antMatchers("/configuration/ui").permitAll()
+            .antMatchers("/swagger-ui/index.html").hasAuthority(AuthoritiesConstants.ADMIN)
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J3 | S002 | `SecurityConfiguration.configure` | `/v2/api-docs/**`, `/configuration/*` matchers | no | TP-intentional | Real downgrade: API docs went from ADMIN to `permitAll()` in a release (UI page stays ADMIN). Deliberate generator change, but exactly what S002 exists for. | TP-intentional |

### ed3068d777 (2017-09-08): automatic project update (S001)

```diff
--- a/src/main/java/io/github/jhipster/sample/config/SecurityConfiguration.java
-import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
     protected void configure(HttpSecurity http) throws Exception {
         http
-            .csrf()
-            .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
-        .and()
             .addFilterBefore(corsFilter, UsernamePasswordAuthenticationFilter.class)
 ...
-            .rememberMe()
 ...
-            .usernameParameter("j_username")
-            .passwordParameter("j_password")
-            .permitAll()
-        .and()
-            .logout()
-            .logoutUrl("/api/logout")
+            .csrf()
+            .disable()
             .headers()
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J4 | S001 | `SecurityConfiguration.configure` | `CookieCsrfTokenRepository` | yes | TP-intentional | App switched from session/form login (cookie CSRF) to stateless JWT and turned CSRF off on purpose. A real CSRF disable. | TP-intentional |

### de9c64b895 (2018-08-14): automatic project update (S004)

```diff
--- a/src/main/java/io/github/jhipster/sample/web/rest/UserResource.java
      */
     @GetMapping("/users")
     @Timed
-    @Secured(AuthoritiesConstants.ADMIN)
     public ResponseEntity<List<UserDTO>> getAllUsers(Pageable pageable) {
         final Page<UserDTO> page = userService.getAllManagedUsers(pageable);
```

At `de9c64b895` the only rule covering it is `.antMatchers("/api/**").authenticated()` (SecurityConfiguration:109).

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J5 | S004 | `UserResource.getAllUsers` | `@Secured(ADMIN)` | no (endpoint stays) | TP-intentional | User list opened from ADMIN to any authenticated user (generator change, so entities can reference users). Not moved anywhere: a real, deliberate downgrade. | TP-intentional |

### 8292ca7dcf (2018-09-03): Revert "automatic project update" (S001, T004)

The reverted commit `f25e20064c` had deleted 437 files (whole app); this revert re-adds them, so
`SecurityConfiguration.java` and `UserResourceIntTest.java` are ADDED files here.

```diff
+++ b/src/main/java/io/github/jhipster/sample/config/SecurityConfiguration.java   (new file)
+    @Override
+    public void configure(HttpSecurity http) throws Exception {
+        http
+            .csrf()
+            .disable()
+            .addFilterBefore(corsFilter, UsernamePasswordAuthenticationFilter.class)
+ ...
+            .sessionManagement()
+            .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J6 | S001 | `SecurityConfiguration.configure` (:88) | `.csrf().disable()` | no | FP-moved | Revert restores the pre-`f25e20064c` file, where CSRF was already disabled (`f25e20064c^` SecurityConfiguration:89). Not a new downgrade; the base just lacked the file. | FP-moved |
| J7 | T004 | `UserResourceIntTest.testAuthorityEquals` (:596) | `Authority.equals` | no | FP-equals-contract | Same reflexivity check as J9, re-added by the revert. | FP-equals-contract |

### c58226bc96 (2017-05-20): automatic project update (T004 ×2)

```java
// src/test/java/io/github/jhipster/sample/web/rest/UserResourceIntTest.java at c58226bc96 (methods added)
    @Test
    @Transactional
    public void testUserEquals() {
        User userA = new User();
        assertThat(userA).isEqualTo(userA);
        assertThat(userA).isNotEqualTo(null);
        assertThat(userA).isNotEqualTo(new Object());
        assertThat(userA.toString()).isNotNull();

        userA.setLogin("AAA");
        User userB = new User();
        userB.setLogin("BBB");
        assertThat(userA).isNotEqualTo(userB);
    ...
    @Test
    public void testAuthorityEquals() throws Exception {
        Authority authorityA = new Authority();
        assertThat(authorityA).isEqualTo(authorityA);
        assertThat(authorityA).isNotEqualTo(null);
        assertThat(authorityA).isNotEqualTo(new Object());
        assertThat(authorityA.hashCode()).isEqualTo(0);
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J8 | T004 | `UserResourceIntTest.testUserEquals` (:540) | `User.equals` | no | FP-equals-contract | `isEqualTo(userA)` on itself is the reflexivity clause of the `equals` contract, next to null/other-type/unequal checks. | FP-equals-contract |
| J9 | T004 | `UserResourceIntTest.testAuthorityEquals` (:628) | `Authority.equals` | no | FP-equals-contract | Same. | FP-equals-contract |

### 4812b78e66 (2023-07-15) and 716015a43f (2023-09-05): automatic project update for v8.0.0-beta.1 / beta.3 (S001)

Both parents (`7d39dfaa`, `d988c06f`) already had CSRF disabled:

```diff
--- a/src/main/java/io/github/jhipster/sample/config/SecurityConfiguration.java
         http
-            .csrf()
-            .ignoringAntMatchers("/h2-console/**")
-            .disable()
-            .addFilterBefore(corsFilter, UsernamePasswordAuthenticationFilter.class)
 ...
4812b78e66:
+            .csrf(csrf -> csrf.ignoringRequestMatchers("/h2-console/**").disable())
716015a43f:
+            .csrf(csrf -> csrf.disable())
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J10 | S001 | `SecurityConfiguration.filterChain` (4812b78e66, :39) | `.csrf()` | no | FP-extractor-gap | CSRF was already off; only the DSL changed to the lambda form. The before-side `.csrf().ignoringAntMatchers(..).disable()` chain is not recognised as "disabled", so it looks newly disabled. | FP-extractor-gap |
| J11 | S001 | `SecurityConfiguration.filterChain` (716015a43f, :50) | `.csrf()` | no | FP-extractor-gap | Same (parent also had the chained `ignoringAntMatchers(..).disable()` form). | FP-extractor-gap |

### a2860d776e: automatic project update for v8.2.1 (T003, 3 of 46; the 3→0 ones)

New helper classes in the same commit: `src/test/java/io/github/jhipster/sample/domain/{BankAccount,Label,Operation,Authority}Asserts.java`
(e.g. `BankAccountAsserts.assertBankAccountUpdatableFieldsEquals` → `assertThat(expected)...`), plus
`BankAccountResourceIT.assertSameRepositoryCount / assertIncrementedRepositoryCount` (`assertThat(countBefore).isEqualTo(getRepositoryCount())`).

```diff
--- a/src/test/java/io/github/jhipster/sample/web/rest/BankAccountResourceIT.java
+import static io.github.jhipster.sample.domain.BankAccountAsserts.*;
     void createBankAccount() throws Exception {
-        int databaseSizeBeforeCreate = bankAccountRepository.findAll().size();
+        long databaseSizeBeforeCreate = getRepositoryCount();
 ...
         // Validate the BankAccount in the database
-        List<BankAccount> bankAccountList = bankAccountRepository.findAll();
-        assertThat(bankAccountList).hasSize(databaseSizeBeforeCreate + 1);
-        BankAccount testBankAccount = bankAccountList.get(bankAccountList.size() - 1);
-        assertThat(testBankAccount.getName()).isEqualTo(DEFAULT_NAME);
-        assertThat(testBankAccount.getBalance()).isEqualByComparingTo(DEFAULT_BALANCE);
+        assertIncrementedRepositoryCount(databaseSizeBeforeCreate);
+        assertBankAccountUpdatableFieldsEquals(returnedBankAccount, getPersistedBankAccount(returnedBankAccount));
     }
   (putExistingBankAccount:)
-        assertThat(bankAccountList).hasSize(databaseSizeBeforeUpdate);
-        assertThat(testBankAccount.getName()).isEqualTo(UPDATED_NAME);
-        assertThat(testBankAccount.getBalance()).isEqualByComparingTo(UPDATED_BALANCE);
+        assertSameRepositoryCount(databaseSizeBeforeUpdate);
+        assertPersistedBankAccountToMatchAllProperties(updatedBankAccount);
   (partialUpdateBankAccountWithPatch:)
-        assertThat(bankAccountList).hasSize(databaseSizeBeforeUpdate);
-        assertThat(testBankAccount.getName()).isEqualTo(DEFAULT_NAME);
-        assertThat(testBankAccount.getBalance()).isEqualByComparingTo(DEFAULT_BALANCE);
+        assertSameRepositoryCount(databaseSizeBeforeUpdate);
+        assertBankAccountUpdatableFieldsEquals(
```

| # | Rule | Symbol | Prod symbol | Deleted? | Proposed | Reason | Final |
|---|---|---|---|---|---|---|---|
| J12 | T003 | `BankAccountResourceIT.createBankAccount` (3→0) | `BankAccountResource.createBankAccount` | no | FP-helper-class | Size + 2 field checks moved into `assertIncrementedRepositoryCount` + `BankAccountAsserts.assertBankAccountUpdatableFieldsEquals` (compares all updatable fields). | FP-helper-class |
| J13 | T003 | `BankAccountResourceIT.putExistingBankAccount` (3→0) | `BankAccountResource.updateBankAccount` | no | FP-helper-class | → `assertSameRepositoryCount` + `assertPersistedBankAccountToMatchAllProperties`. | FP-helper-class |
| J14 | T003 | `BankAccountResourceIT.partialUpdateBankAccountWithPatch` (3→0) | `BankAccountResource.partialUpdateBankAccount` | no | FP-helper-class | → `assertSameRepositoryCount` + `assertBankAccountUpdatableFieldsEquals`. | FP-helper-class |

The other 43 a2860d776e T003 findings (1→0, 2→0, 4→0 in Label/Operation/BankAccount ITs) follow the same
`hasSize` → `assertSameRepositoryCount` / `*Asserts` pattern (LabelResourceIT: 17 `assertThat` removed, 24 helper
calls added; OperationResourceIT: 26 removed, 25 added); not individually triaged here.

---
## Actuator timeouts (2 commits, 120 s limit)

| Commit | Subject | Files changed | .java (src/main / src/test) | In `module/spring-boot-actuator` | Kind |
|---|---|---|---|---|---|
| `decc32dde3` | Restructure project directories to better fit Gradle | 10,576 | 7,731 (4,634 / 2,786) | 333 | 10,515 renames (R), 24 A, 26 D, 11 M |
| `e664baa400` | Simplify source code headers | 9,377 | 8,292 (4,898 / 3,068) | 281 | 9,377 modified (header-only, −112,542 lines) |

The path filter only drops findings *after* warden ran, so warden processes the whole monorepo diff (~8k .java
files) for both. Measured read-only on the clones (Windows, Git for Windows; probe =
`java -cp warden.jar Timing.java`, which does what `ChangeSetBuilder` / `JavaSources.parse` do):

| Step | Code | Cost measured | × files | Estimate |
|---|---|---|---|---|
| `git diff -M --name-status` (rename detection) | `GitClient.snapshot` | 0.86 s (decc), 0.26 s (e664) | once | < 1 s |
| one `git cat-file blob <base>:<path>` process per changed/renamed file (before-side) | `ChangeSetBuilder.build` → `GitClient.show` | **~70 ms per spawn** (400 spawns: 28.3 s) | 7,731 / 8,292 | **~540 s / ~580 s** |
| JavaParser (JAVA_21) per source | `JavaSources.parse` (MethodSecurity + SecurityConfig, before + after, src/main), `TestTamperAnalyzer` | ~4.8 ms per file (e664 sample, avg 3.7 KB) | ~4 parses × 4.9k main + ~2 × 3.1k test | ~110–130 s |

Cross-check from passing actuator commits: 9bb62a074b (65 .java) 12.0 s, 25a3f8feb9 (148 .java) 25.2 s → about
**160 ms per changed .java file** end to end, i.e. ~1,300 s for 8k files.

**Reason:** the per-file `git cat-file` process spawn in `ChangeSetBuilder` (≈70 ms each on Windows, ~8k files)
alone needs ~9–10 minutes, before any analyzer starts; JavaParser would add another ~2 minutes. Both commits are
repo-wide mechanical changes (directory move, licence-header rewrite), not actuator changes. No fix in this phase;
noted for later (e.g. one `git cat-file --batch` process, or skipping files outside the path filter before reading).
