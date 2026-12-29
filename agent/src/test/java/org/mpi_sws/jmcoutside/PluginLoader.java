package org.mpi_sws.jmcoutside;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;

/**
 * A loader of a program, which counts the class files that it is asked for with {@link
 * LoaderHelper}. The JVM loads that class at its first use.
 */
public class PluginLoader extends URLClassLoader {

    private int asked;

    /**
     * Creates the loader.
     *
     * @param urls where the classes are
     * @param parent the loader that is asked first
     */
    public PluginLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        asked = LoaderHelper.next(asked);
        return super.getResourceAsStream(name);
    }
}
