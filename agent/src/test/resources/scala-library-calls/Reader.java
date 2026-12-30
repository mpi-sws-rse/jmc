package org.other;

import scala.math.package$;

/** A class of the program outside the packages of the agent, which reads an object of the library. */
public final class Reader {
    public static boolean sees() {
        return package$.MODULE$ != null;
    }
}
