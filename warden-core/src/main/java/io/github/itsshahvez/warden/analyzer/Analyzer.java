package io.github.itsshahvez.warden.analyzer;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.Finding;
import java.util.List;

/** One static rule family. Pure: sees only the ChangeSet, never git or the filesystem. */
public interface Analyzer {

    List<Finding> analyze(ChangeSet changes);
}
