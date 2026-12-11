package com.netcracker.cloud.security.core.utils.tls;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class TlsUtilsClassLoaderTest {

    private static final String TLS_PACKAGE = "com.netcracker.cloud.security.core.utils.tls.";

    @Test
    void usesDefiningClassLoaderInsteadOfThreadContextClassLoader() throws Exception {
        URL mainClasses = TlsUtils.class.getProtectionDomain().getCodeSource().getLocation();
        URL testClasses = TlsUtilsClassLoaderTest.class.getProtectionDomain().getCodeSource().getLocation();
        URL[] classPath = {mainClasses, testClasses};
        ClassLoader parent = TlsUtilsClassLoaderTest.class.getClassLoader();

        try (URLClassLoader definingLoader = new ChildFirstClassLoader(classPath, parent);
             URLClassLoader conflictingContextLoader = new ChildFirstClassLoader(classPath, parent)) {
            Thread thread = Thread.currentThread();
            ClassLoader originalContextLoader = thread.getContextClassLoader();
            try {
                // The conflicting context loader defines its own TlsConfig and TestTlsConfig classes.
                // The old ServiceLoader.load(TlsConfig.class) would use this loader and fail the
                // subtype check against the TlsConfig class loaded by definingLoader.
                thread.setContextClassLoader(conflictingContextLoader);

                Class<?> tlsUtils = Class.forName(TlsUtils.class.getName(), true, definingLoader);
                Field instance = tlsUtils.getDeclaredField("INSTANCE");
                instance.setAccessible(true);
                Object selected = instance.get(null);

                assertNotNull(selected);
                assertEquals(TestTlsConfig.class.getName(), selected.getClass().getName());
                assertSame(definingLoader, selected.getClass().getClassLoader());
            } finally {
                thread.setContextClassLoader(originalContextLoader);
            }
        }
    }

    private static final class ChildFirstClassLoader extends URLClassLoader {
        ChildFirstClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith(TLS_PACKAGE)) {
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
