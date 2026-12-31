package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * Stored application logins carry plaintext credentials and must only be
 * accessible by the owning user where the operating system supports it.
 */
public final class LoginStoreTest {

    public void run() {
        Harness.suite("login store permissions");

        Harness.test("saved credentials and recorded logins restrict directory and file permissions", () -> {
            withTempHome(home -> {
                LoginStore.save(new LoginStore.Credentials("admin login", "alice", "s3cr3t"));
                LoginStore.RecordedLogin rec = new LoginStore.RecordedLogin();
                rec.label = "recorded flow";
                rec.script = "click(#go)";
                rec.statusUrl = "https://example.test/me";
                rec.confirmationText = "Signed in";
                LoginStore.save(rec);

                Path dir = home.resolve(".osertsuite/library/login");
                Path credFile = dir.resolve("admin login.txt");
                Path recFile = dir.resolve("recorded flow.txt");
                Expect.isTrue(Files.isRegularFile(credFile), "credentials file created");
                Expect.isTrue(Files.isRegularFile(recFile), "recorded login file created");
                try (var s = Files.list(dir)) {
                    Expect.equal((int) s.filter(p -> p.getFileName().toString().endsWith(".new")).count(), 0,
                            "no leftover temp files");
                }
                assertOwnerOnlyDir(dir);
                assertOwnerOnlyFile(credFile);
                assertOwnerOnlyFile(recFile);

                Expect.equal(LoginStore.names(), List.of("admin login", "recorded flow"), "names sorted");
                Object loadedCred = LoginStore.load("admin login");
                Expect.isTrue(loadedCred instanceof LoginStore.Credentials, "credentials type");
                Expect.equal(((LoginStore.Credentials) loadedCred).username, "alice", "username round-trips");
                Expect.equal(((LoginStore.Credentials) loadedCred).password, "s3cr3t", "password round-trips");
                Object loadedRec = LoginStore.load("recorded flow");
                Expect.isTrue(loadedRec instanceof LoginStore.RecordedLogin, "recorded type");
                Expect.equal(((LoginStore.RecordedLogin) loadedRec).script, "click(#go)", "script round-trips");
            });
        });

        Harness.test("resaving over a permissive existing login file restricts it to owner only", () -> {
            withTempHome(home -> {
                Path dir = home.resolve(".osertsuite/library/login");
                Files.createDirectories(dir);
                Path target = dir.resolve("legacy.txt");
                Files.writeString(target, "kind=credentials\n");
                if (Files.getFileAttributeView(dir, PosixFileAttributeView.class) != null) {
                    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
                    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r--r--"));
                }

                LoginStore.save(new LoginStore.Credentials("legacy", "bob", "updated"));
                assertOwnerOnlyDir(dir);
                assertOwnerOnlyFile(target);
                Object loaded = LoginStore.load("legacy");
                Expect.equal(((LoginStore.Credentials) loaded).password, "updated", "overwritten login reloads");
            });
        });

        Harness.test("a damaged login file loads as nothing instead of throwing", () -> {
            withTempHome(home -> {
                // A broken backslash-u escape makes Properties.load throw IllegalArgumentException, not IOException.
                Path dir = home.resolve(".osertsuite/library/login");
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("damaged.txt"), "kind=credentials\nusername=a\\u00zz\n");
                Object loaded;
                try { loaded = LoginStore.load("damaged"); }
                catch (RuntimeException e) { throw new AssertionError("load threw " + e, e); }
                Expect.isTrue(loaded == null, "nothing loaded, got " + loaded);
            });
        });
    }

    private interface HomeBody { void run(Path home) throws Exception; }

    private static void withTempHome(HomeBody body) {
        String prev = System.getProperty("user.home");
        Path home = null;
        try {
            home = Files.createTempDirectory("osertsuite-login-home");
            System.setProperty("user.home", home.toString());
            body.run(home);
        } catch (AssertionError e) {
            throw e;
        } catch (Exception e) {
            throw new AssertionError(e.toString(), e);
        } finally {
            if (prev != null) System.setProperty("user.home", prev);
            if (home != null) delete(home);
        }
    }

    private static void assertOwnerOnlyDir(Path dir) throws Exception {
        if (Files.getFileAttributeView(dir, PosixFileAttributeView.class) != null) {
            Expect.equal(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)),
                    "rwx------", "login directory permissions");
        } else {
            var acl = Files.getFileAttributeView(dir, AclFileAttributeView.class).getAcl();
            Expect.equal(acl.size(), 1, "one entry in directory ACL");
            Expect.isTrue(acl.get(0).principal().equals(Files.getOwner(dir)), "directory ACL belongs to owner");
        }
    }

    private static void assertOwnerOnlyFile(Path file) throws Exception {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            Expect.equal(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)),
                    "rw-------", "login file permissions");
        } else {
            var acl = Files.getFileAttributeView(file, AclFileAttributeView.class).getAcl();
            Expect.equal(acl.size(), 1, "one entry in file ACL");
            Expect.isTrue(acl.get(0).principal().equals(Files.getOwner(file)), "file ACL belongs to owner");
        }
    }

    private static void delete(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }
}
