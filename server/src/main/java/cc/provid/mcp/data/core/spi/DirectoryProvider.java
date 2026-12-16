package cc.provid.mcp.data.core.spi;

import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.require;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.core.Auth;

import java.util.*;

public interface DirectoryProvider {
    DirectorySnapshot snapshot(DirectorySource source) throws Exception;

    // Collect the entire traversal off-store. A failed traversal never replaces the active
    // snapshot.
    final class Batch {
        public final Map<String, DirectoryUnit> units = new TreeMap<>();
        public final Map<String, DirectoryPerson> people = new TreeMap<>();
        public final Set<String> pages = new HashSet<>();

        public void page(String cursor) {
            require(pages.size() < 10000 && pages.add(cursor), "DIRECTORY_CURSOR");
        }

        public void unit(String id, String name, String parent) {
            require(id != null && !id.isBlank() && units.size() < 10000, "INVALID_UNIT");
            var next = new DirectoryUnit(id, name, parent);
            var old = units.putIfAbsent(id, next);
            require(old == null || old.equals(next), "UNIT_CONFLICT");
        }

        public void person(String id, String name, String dept, DirectoryStatus status) {
            require(id != null && !id.isBlank() && units.containsKey(dept), "INVALID_MEMBER");
            var old =
                    people.computeIfAbsent(
                            id, k -> new DirectoryPerson(id, name, new TreeSet<>(), status));
            require(old.status() == status, "MEMBER_CONFLICT");
            old.departments().add(dept);
        }

        public DirectorySnapshot finish(long version) {
            require(!units.isEmpty(), "INCOMPLETE_DIRECTORY");
            return new DirectorySnapshot(units, people, Auth.now(), version);
        }
    }
}
