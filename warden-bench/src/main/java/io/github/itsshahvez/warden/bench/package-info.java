/**
 * False-positive benchmark (phase 6a): runs the real {@code warden.jar} ({@code verify --ci --static-only}) over the
 * last N non-merge commits of real Spring repos cloned outside this repo, and summarizes BLOCKs for human triage.
 * Not part of {@code warden.jar}; analyzers are never changed here.
 */
package io.github.itsshahvez.warden.bench;
