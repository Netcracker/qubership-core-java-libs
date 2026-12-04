package com.netcracker.cloud.security.core.utils.tls;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class TlsUtilsSelectionTest {

    private static final String SERVICES_RESOURCE = "META-INF/services/" + TlsConfig.class.getName();

    @TempDir
    Path tempDir;

    @Test
    void selectsHighestPriorityProviderVisibleToDefiningLoader() {
        ClassLoader owner = TlsUtils.class.getClassLoader();

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, owner);

        assertInstanceOf(TestTlsConfig.class, selected);
        assertEquals(100, selected.priority());
    }

    @Test
    void usesProviderVisibleOnlyThroughContextLoaderWhenItHasHigherPriority() throws IOException {
        ClassLoader owner = TlsUtils.class.getClassLoader();
        // Child-first for ContextOnlyTlsConfig, parent-first for everything else: the provider is only
        // registered for this loader, and it is a TlsConfig of the same type as the owner's.
        ClassLoader context = new ServicesOverrideClassLoader(new URL[]{codeLocation(ContextOnlyTlsConfig.class)},
                owner, servicesFile(ContextOnlyTlsConfig.class), true);

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, context);

        // The provider is a copy defined by the context loader, so compare by name, not by Class identity.
        assertEquals(ContextOnlyTlsConfig.class.getName(), selected.getClass().getName());
        assertEquals(200, selected.priority());
    }

    @Test
    void ignoresContextProvidersWhoseTlsConfigTypeComesFromAnotherLoader() throws IOException {
        ClassLoader owner = TlsUtils.class.getClassLoader();
        // Own copies of TlsConfig and the provider, not connected to the owner's TlsConfig: this reproduces the
        // "not a subtype" situation. Such providers must be ignored and the owner's provider must be used.
        ClassLoader context = new ServicesOverrideClassLoader(
                new URL[]{codeLocation(TlsConfig.class), codeLocation(ContextOnlyTlsConfig.class)},
                null, servicesFile(ContextOnlyTlsConfig.class), true);

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, context);

        assertEquals(TestTlsConfig.class, selected.getClass());
        assertEquals(100, selected.priority());
    }

    @Test
    void nullContextLoaderUsesOwnerProviders() {
        ClassLoader owner = TlsUtils.class.getClassLoader();

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, null);

        assertEquals(100, selected.priority());
    }

    private static URL codeLocation(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    private URL servicesFile(Class<?> provider) throws IOException {
        Path file = Files.createTempFile(tempDir, "services", ".txt");
        Files.write(file, provider.getName().getBytes(StandardCharsets.UTF_8));
        return file.toUri().toURL();
    }

    /**
     * Exposes a services file only for TlsConfig and, optionally, defines {@link ContextOnlyTlsConfig} itself
     * (child-first) so that it is a separate class from the owner's copy when no parent is given.
     */
    private static final class ServicesOverrideClassLoader extends URLClassLoader {
        private final URL services;
        private final boolean childFirstProvider;

        ServicesOverrideClassLoader(URL[] urls, ClassLoader parent, URL services, boolean childFirstProvider) {
            super(urls, parent);
            this.services = services;
            this.childFirstProvider = childFirstProvider;
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            if (SERVICES_RESOURCE.equals(name)) {
                return Collections.enumeration(Collections.singletonList(services));
            }
            return super.getResources(name);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (childFirstProvider && name.equals(ContextOnlyTlsConfig.class.getName())) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        loaded = findClass(name);
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }
    }
}
