package pt.tfd.replication;

import java.util.Set;

public interface FailureDetector {
    Set<Integer> suspected();
}
