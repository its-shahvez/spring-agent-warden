package io.github.itsshahvez.warden.analyzer.test;

/**
 * How much an assertion actually pins down behaviour.
 * <ul>
 *   <li>STRONG: equality, throws, specific-value checks, Mockito verify with real arguments.</li>
 *   <li>WEAK: not-null, literal true, loose checks ({@code x != null}, {@code x > 0}, {@code !isEmpty()}).</li>
 *   <li>NONE: looks like an assertion but checks nothing (bare AssertJ {@code assertThat(x)}).</li>
 * </ul>
 */
public enum AssertionStrength {
    STRONG,
    WEAK,
    NONE
}
