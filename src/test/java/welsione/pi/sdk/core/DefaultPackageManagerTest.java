package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DefaultPackageManager: settings persistence, local package resolution, resource discovery. */
class DefaultPackageManagerTest {

    @Test
    void managesConfiguredPackagesAndResolvesLocalResources(@TempDir Path tempDir) throws Exception {
        Path agentDir = tempDir.resolve("agent");
        Path project = tempDir.resolve("project");
        Files.createDirectories(agentDir);
        Files.createDirectories(project);
        Path packageDir = tempDir.resolve("my-package");
        Files.createDirectories(packageDir.resolve("extensions"));
        Files.createDirectories(packageDir.resolve("skills/demo"));
        Files.createDirectories(packageDir.resolve("prompts"));
        Files.writeString(packageDir.resolve("extensions/ext.ts"), "export default function(){}");
        Files.writeString(packageDir.resolve("skills/demo/SKILL.md"), "---\ndescription: demo\n---\nbody");
        Files.writeString(packageDir.resolve("prompts/review.md"), "---\ndescription: review\n---\nreview $1");

        SettingsManager settings = SettingsManager.create(project, agentDir);
        settings.setProjectTrusted(true);
        DefaultPackageManager manager = new DefaultPackageManager(new DefaultPackageManager.Options()
                .cwd(project).agentDir(agentDir).settingsManager(settings));
        assertTrue(manager.addSourceToSettings(packageDir.toString(), true));
        assertFalse(manager.addSourceToSettings(packageDir.toString(), true));

        List<DefaultPackageManager.ConfiguredPackage> packages = manager.listConfiguredPackages();
        assertEquals(1, packages.size());
        assertEquals("project", packages.get(0).scope);
        assertNotNull(packages.get(0).installedPath);

        DefaultPackageManager.ResolvedPaths resolved = manager.resolve();
        assertEquals(1, resolved.extensions.size());
        assertEquals(1, resolved.skills.size());
        assertEquals(1, resolved.prompts.size());
        assertEquals(packageDir.toString(), manager.getInstalledPath(packageDir.toString(), "project"));
        assertNull(manager.getInstalledPath("npm:does-not-exist", "user"));

        assertTrue(manager.removeSourceFromSettings(packageDir.toString(), true));
        assertTrue(manager.listConfiguredPackages().isEmpty());
    }

    @Test
    void parseAndResolveNpmAndGitSourcesWithoutNetwork(@TempDir Path tempDir) throws Exception {
        Path agentDir = tempDir.resolve("agent");
        Path project = tempDir.resolve("project");
        Files.createDirectories(agentDir);
        Files.createDirectories(project);
        SettingsManager settings = SettingsManager.create(project, agentDir);
        DefaultPackageManager manager = new DefaultPackageManager(new DefaultPackageManager.Options()
                .cwd(project).agentDir(agentDir).settingsManager(settings));
        manager.addSourceToSettings("npm:example-pkg@1.2.3", false);
        manager.addSourceToSettings("https://github.com/example/repo.git#main", false);
        List<DefaultPackageManager.ConfiguredPackage> packages = manager.listConfiguredPackages();
        assertEquals(2, packages.size());
        String npmPath = manager.getInstalledPath("npm:example-pkg@1.2.3", "user");
        assertNull(npmPath);
        // Missing packages are skipped unless onMissing requests install.
        assertTrue(manager.resolve(source -> "skip").extensions.isEmpty());
    }
}
