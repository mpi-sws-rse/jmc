package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassWriter;

/**
 * A class writer that takes the common superclass of two types, which it needs to compute stack
 * frames, from a {@link ClassHierarchy}. ASM's own way is to load both classes.
 */
final class HierarchyClassWriter extends ClassWriter {

    private final ClassHierarchy hierarchy;

    /**
     * Creates a writer that computes the maximum sizes and the stack frames.
     *
     * @param hierarchy the hierarchy of the class being transformed
     */
    HierarchyClassWriter(ClassHierarchy hierarchy) {
        super(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        this.hierarchy = hierarchy;
    }

    @Override
    protected String getCommonSuperClass(String type1, String type2) {
        return hierarchy.commonSuperClass(type1, type2);
    }
}
