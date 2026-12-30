package org.mpi_sws.jmc.mp.cutoff;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * As {@link LifecycleChildMain}, with a class loader that does not find a class of JMC when the calling thread has said
 * so by the property {@link #FAIL}. This stands for a load that fails for a reason of the JVM, such as too many open
 * files. The classes of the tests are always found.
 */
public final class LifecycleLinkageMain {

    /** Property with the identity of the thread whose loads fail. */
    static final String FAIL = "cutoff.test.linkage.fail";

    private LifecycleLinkageMain() {}

    /** The mark of the calling thread for {@link #FAIL}. */
    static String me() {
        return Integer.toString(System.identityHashCode(Thread.currentThread()));
    }

    /** Loads everything but the JDK itself. */
    private static final class Loader extends URLClassLoader {
        Loader(URL[] urls) {
            super(urls, ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.startsWith("org.mpi_sws.jmc.") && !name.contains(".mp.cutoff.") && !name.contains(".Lifecycle")
                    && me().equals(System.getProperty(FAIL))) {
                System.out.println("LINKAGE-FAILURE " + name);
                throw new NoClassDefFoundError(name);
            }
            return super.findClass(name);
        }
    }

    /**
     * Runs the case.
     *
     * @param args the name of the case
     * @throws Exception if the child cannot be set up
     */
    public static void main(String[] args) throws Exception {
        List<URL> urls = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(url(entry));
        }
        Loader loader = new Loader(urls.toArray(new URL[0]));
        Thread.currentThread().setContextClassLoader(loader);
        loader.loadClass(LifecycleChildMain.class.getName()).getMethod("main", String[].class)
                .invoke(null, (Object) args);
    }

    private static URL url(String entry) throws MalformedURLException {
        return Path.of(entry).toUri().toURL();
    }
}
