package io.github.eylexlive.discord2fa.buildcheck;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Minimal, dependency-free class-file reader for the build checks (package P): class-file version, class kind,
 * hierarchy, declared members, and every symbolic reference in the constant pool and in member descriptors.
 * Reads any class-file version (it does not interpret attributes), so it works on jars built for newer Java
 * releases than the JDK running the check, and on the {@code .sig} files of the JDK's {@code ct.sym}.
 */
public final class ClassFile {

    /** Kind of a member reference in the constant pool. */
    public enum RefKind {
        FIELD, METHOD, INTERFACE_METHOD
    }

    /** A Fieldref / Methodref / InterfaceMethodref constant. */
    public static final class MemberRef {
        public final RefKind kind;
        public final String owner;
        public final String name;
        public final String descriptor;

        MemberRef(RefKind kind, String owner, String name, String descriptor) {
            this.kind = kind;
            this.owner = owner;
            this.name = name;
            this.descriptor = descriptor;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof MemberRef)) {
                return false;
            }
            MemberRef r = (MemberRef) o;
            return kind == r.kind && owner.equals(r.owner) && name.equals(r.name) && descriptor.equals(r.descriptor);
        }

        @Override
        public int hashCode() {
            return ((kind.hashCode() * 31 + owner.hashCode()) * 31 + name.hashCode()) * 31 + descriptor.hashCode();
        }

        @Override
        public String toString() {
            return kind == RefKind.FIELD ? owner + "." + name + " : " + descriptor : owner + "#" + name + descriptor;
        }
    }

    /** A declared field or method. */
    public static final class Member {
        public final int access;
        public final String name;
        public final String descriptor;

        Member(int access, String name, String descriptor) {
            this.access = access;
            this.name = name;
            this.descriptor = descriptor;
        }

        public boolean isStatic() {
            return (access & 0x0008) != 0;
        }

        public boolean isPrivate() {
            return (access & 0x0002) != 0;
        }

        public boolean isFinal() {
            return (access & 0x0010) != 0;
        }
    }

    public static final int ACC_FINAL = 0x0010;

    public static final int ACC_INTERFACE = 0x0200;
    public static final int ACC_ENUM = 0x4000;

    public final int major;
    public final int access;
    public final String name;
    public final String superName;
    public final List<String> interfaces;
    public final List<Member> fields;
    public final List<Member> methods;
    /** Every Fieldref / Methodref / InterfaceMethodref, in constant-pool order, without duplicates. */
    public final Set<MemberRef> memberRefs;
    /** Every class named by a CONSTANT_Class entry (arrays reduced to their element class, primitives dropped). */
    public final Set<String> classRefs;
    /**
     * Every class named inside a descriptor: of declared fields and methods, of member references, of
     * MethodType and NameAndType constants. A handler method whose parameter is an event class that it never
     * touches has no Class constant, only a descriptor mention; this set catches it.
     */
    public final Set<String> descriptorClassRefs;
    /** Every CONSTANT_String value (used to find reflective names, never for verification). */
    public final Set<String> strings;

    private ClassFile(int major, int access, String name, String superName, List<String> interfaces,
                      List<Member> fields, List<Member> methods, Set<MemberRef> memberRefs, Set<String> classRefs,
                      Set<String> descriptorClassRefs, Set<String> strings) {
        this.major = major;
        this.access = access;
        this.name = name;
        this.superName = superName;
        this.interfaces = interfaces;
        this.fields = fields;
        this.methods = methods;
        this.memberRefs = memberRefs;
        this.classRefs = classRefs;
        this.descriptorClassRefs = descriptorClassRefs;
        this.strings = strings;
    }

    public boolean isInterface() {
        return (access & ACC_INTERFACE) != 0;
    }

    public boolean isFinal() {
        return (access & ACC_FINAL) != 0;
    }

    public boolean isEnum() {
        return (access & ACC_ENUM) != 0;
    }

    /**
     * Reads only the major version (bytes 6-7).
     *
     * @param bytes class file
     * @return major version
     */
    public static int majorOf(byte[] bytes) {
        if (bytes.length < 8 || (bytes[0] & 0xff) != 0xCA || (bytes[1] & 0xff) != 0xFE
                || (bytes[2] & 0xff) != 0xBA || (bytes[3] & 0xff) != 0xBE) {
            throw new IllegalArgumentException("not a class file");
        }
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    /**
     * @param bytes class file
     * @return parsed class
     * @throws IOException on a malformed file
     */
    public static ClassFile parse(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != 0xCAFEBABE) {
            throw new IOException("bad magic");
        }
        in.readUnsignedShort();
        int major = in.readUnsignedShort();
        int count = in.readUnsignedShort();
        int[] tags = new int[count];
        Object[] values = new Object[count];
        int[][] refs = new int[count][];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            tags[i] = tag;
            switch (tag) {
                case 1:
                    values[i] = in.readUTF();
                    break;
                case 3:
                case 4:
                    in.readInt();
                    break;
                case 5:
                case 6:
                    in.readLong();
                    i++;
                    break;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    refs[i] = new int[]{in.readUnsignedShort()};
                    break;
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    refs[i] = new int[]{in.readUnsignedShort(), in.readUnsignedShort()};
                    break;
                case 15:
                    refs[i] = new int[]{in.readUnsignedByte(), in.readUnsignedShort()};
                    break;
                default:
                    throw new IOException("unknown constant tag " + tag + " at " + i);
            }
        }
        int access = in.readUnsignedShort();
        String name = className(tags, values, refs, in.readUnsignedShort());
        int superIndex = in.readUnsignedShort();
        String superName = superIndex == 0 ? null : className(tags, values, refs, superIndex);
        int ifaceCount = in.readUnsignedShort();
        List<String> interfaces = new ArrayList<>();
        for (int i = 0; i < ifaceCount; i++) {
            interfaces.add(className(tags, values, refs, in.readUnsignedShort()));
        }
        List<Member> fields = readMembers(in, values);
        List<Member> methods = readMembers(in, values);

        Set<MemberRef> memberRefs = new LinkedHashSet<>();
        Set<String> classRefs = new LinkedHashSet<>();
        Set<String> descriptorRefs = new LinkedHashSet<>();
        Set<String> strings = new LinkedHashSet<>();
        for (int i = 1; i < count; i++) {
            switch (tags[i]) {
                case 7: {
                    String c = elementClass((String) values[refs[i][0]]);
                    if (c != null) {
                        classRefs.add(c);
                    }
                    break;
                }
                case 8:
                    strings.add((String) values[refs[i][0]]);
                    break;
                case 9:
                case 10:
                case 11: {
                    String owner = className(tags, values, refs, refs[i][0]);
                    int[] nat = refs[refs[i][1]];
                    String n = (String) values[nat[0]];
                    String d = (String) values[nat[1]];
                    RefKind kind = tags[i] == 9 ? RefKind.FIELD : tags[i] == 10 ? RefKind.METHOD : RefKind.INTERFACE_METHOD;
                    memberRefs.add(new MemberRef(kind, owner, n, d));
                    descriptorRefs.addAll(descriptorClasses(d));
                    break;
                }
                case 12:
                    descriptorRefs.addAll(descriptorClasses((String) values[refs[i][1]]));
                    break;
                case 16:
                    descriptorRefs.addAll(descriptorClasses((String) values[refs[i][0]]));
                    break;
                default:
                    break;
            }
        }
        for (Member m : fields) {
            descriptorRefs.addAll(descriptorClasses(m.descriptor));
        }
        for (Member m : methods) {
            descriptorRefs.addAll(descriptorClasses(m.descriptor));
        }
        return new ClassFile(major, access, name, superName, Collections.unmodifiableList(interfaces),
                Collections.unmodifiableList(fields), Collections.unmodifiableList(methods),
                Collections.unmodifiableSet(memberRefs), Collections.unmodifiableSet(classRefs),
                Collections.unmodifiableSet(descriptorRefs), Collections.unmodifiableSet(strings));
    }

    private static List<Member> readMembers(DataInputStream in, Object[] values) throws IOException {
        int n = in.readUnsignedShort();
        List<Member> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int access = in.readUnsignedShort();
            String name = (String) values[in.readUnsignedShort()];
            String desc = (String) values[in.readUnsignedShort()];
            skipAttributes(in);
            out.add(new Member(access, name, desc));
        }
        return out;
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int n = in.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            in.readUnsignedShort();
            int len = in.readInt();
            in.skipBytes(len);
        }
    }

    private static String className(int[] tags, Object[] values, int[][] refs, int index) throws IOException {
        if (tags[index] != 7) {
            throw new IOException("constant " + index + " is not a class");
        }
        return (String) values[refs[index][0]];
    }

    /**
     * @param internalOrArray internal name or array descriptor
     * @return element class internal name, or null for primitive arrays
     */
    public static String elementClass(String internalOrArray) {
        if (!internalOrArray.startsWith("[")) {
            return internalOrArray;
        }
        int i = 0;
        while (internalOrArray.charAt(i) == '[') {
            i++;
        }
        if (internalOrArray.charAt(i) == 'L') {
            return internalOrArray.substring(i + 1, internalOrArray.length() - 1);
        }
        return null;
    }

    /**
     * @param descriptor field or method descriptor
     * @return internal names of all classes mentioned
     */
    public static List<String> descriptorClasses(String descriptor) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < descriptor.length()) {
            char c = descriptor.charAt(i);
            if (c == 'L') {
                int end = descriptor.indexOf(';', i);
                out.add(descriptor.substring(i + 1, end));
                i = end + 1;
            } else {
                i++;
            }
        }
        return out;
    }
}
