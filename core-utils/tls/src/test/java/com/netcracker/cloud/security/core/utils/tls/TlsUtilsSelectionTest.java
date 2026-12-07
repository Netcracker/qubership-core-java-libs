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
import java.util.ServiceConfigurationError;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                owner, servicesFile(ContextOnlyTlsConfig.class), Set.of(ContextOnlyTlsConfig.class.getName()));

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
                null, servicesFile(ContextOnlyTlsConfig.class), Set.of(ContextOnlyTlsConfig.class.getName()));

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, context);

        assertEquals(TestTlsConfig.class, selected.getClass());
        assertEquals(100, selected.priority());
    }

    @Test
    void usesCompatibleContextProviderWhenAnotherContextProviderIsIncompatible() throws IOException {
        ClassLoader owner = TlsUtils.class.getClassLoader();
        // One context provider has its own TlsConfig type (incompatible), the other is loaded from the owner
        // (compatible). The incompatible provider is listed first so the test fails if its error aborts the scan.
        ClassLoader context = new ServicesOverrideClassLoader(
                new URL[]{codeLocation(TlsConfig.class), codeLocation(IncompatibleTlsConfig.class)},
                owner,
                servicesFile(IncompatibleTlsConfig.class, ContextOnlyTlsConfig.class),
                Set.of(TlsConfig.class.getName(), TestTlsConfig.class.getName(),
                        IncompatibleTlsConfig.class.getName()));

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, context);

        assertEquals(ContextOnlyTlsConfig.class.getName(), selected.getClass().getName());
        assertEquals(200, selected.priority());
    }

    @Test
    void propagatesInstantiationFailuresFromContextProvider() throws IOException {
        ClassLoader owner = TlsUtils.class.getClassLoader();
        ClassLoader context = new ServicesOverrideClassLoader(
                new URL[]{}, owner, servicesFile(BrokenTlsConfig.class), Set.of());

        ServiceConfigurationError error = assertThrows(ServiceConfigurationError.class,
                () -> TlsUtils.selectTlsConfig(owner, context));

        assertNotNull(error.getMessage());
        assertTrue(error.getMessage().contains("could not be instantiated"));
        assertInstanceOf(ServiceConfigurationError.class, error.getCause());
        assertInstanceOf(IllegalStateException.class, error.getCause().getCause());
    }

    @Test
    void keepsDefiningLoaderProviderOnEqualPriority() throws IOException {
        ClassLoader owner = TlsUtils.class.getClassLoader();
        ClassLoader context = new ServicesOverrideClassLoader(
                new URL[]{codeLocation(ContextEqualPriorityTlsConfig.class)},
                owner,
                servicesFile(ContextEqualPriorityTlsConfig.class),
                Set.of());

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, context);

        assertEquals(TestTlsConfig.class, selected.getClass());
        assertEquals(100, selected.priority());
    }

    @Test
    void nullContextLoaderFallsBackToSystemAndKeepsOwnerProvider() {
        ClassLoader owner = TlsUtils.class.getClassLoader();

        TlsConfig selected = TlsUtils.selectTlsConfig(owner, null);

        assertEquals(TestTlsConfig.class, selected.getClass());
        assertEquals(100, selected.priority());
    }

    private static URL codeLocation(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    private URL servicesFile(Class<?>... providers) throws IOException {
        Path file = Files.createTempFile(tempDir, "services", ".txt");
        StringBuilder content = new StringBuilder();
        for (Class<?> provider : providers) {
            content.append(provider.getName()).append('\n');
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file.toUri().toURL();
    }

    /**
     * Exposes a services file only for TlsConfig and optionally loads selected classes child-first, so a provider
     * can be defined by this loader rather than by the owner's loader.
     */
    private static final class ServicesOverrideClassLoader extends URLClassLoader {
        private final URL services;
        private final Set<String> childFirstClasses;

        ServicesOverrideClassLoader(URL[] urls, ClassLoader parent, URL services, Set<String> childFirstClasses) {
            super(urls, parent);
            this.services = services;
            this.childFirstClasses = Set.copyOf(childFirstClasses);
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
            if (childFirstClasses.contains(name)) {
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
