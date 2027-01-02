package com.vivokit.gsmod;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 轻量 DEX 索引：只解析表头 + 类型/字段/方法引用表，不解析字节码、不加载类。
 * <p>
 * 目的：按“结构特征”找类（父类是谁、有哪些字段类型、有哪些方法签名），
 * 完全不依赖 R8 每次发版都会重新洗牌的混淆名。
 */
final class DexIndex {

    static final class Cls {
        final String name;          // 描述符形式，如 "Lcom/foo/Bar;"
        String superName;           // 描述符，可能为 null
        int access;
        final ArrayList<String> fieldTypes = new ArrayList<>(4);

        Cls(String name) {
            this.name = name;
        }

        boolean isInterface() {
            return (access & 0x200) != 0;
        }

        boolean isAbstract() {
            return (access & 0x400) != 0;
        }
    }

    /** 需要收集的方法签名（proto 字符串）。只有命中的才会被记录，省内存。 */
    private static final HashSet<String> PROBES = new HashSet<>(Arrays.asList(
            "(ILandroid/view/View;Landroid/view/ViewGroup;)Landroid/view/View;",
            "(ILjava/util/ArrayList;Ljava/lang/String;ILjava/lang/String;)V",
            "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;"
                    + "Lcom/vivo/globalsearch/business_common/channel/WebChannelHelper$ChannelScene;)V",
            "(Landroid/content/Context;)Ljava/util/concurrent/CopyOnWriteArrayList;",
            "(Landroid/content/Context;)Ljava/lang/String;",
            "(Landroid/content/Context;Ljava/lang/String;)Z",
            "(Lcom/vivo/globalsearch/business_common/bean/SearchInfoItem;Z)V",
            "(Landroidx/preference/Preference;)Z"
    ));

    private final HashMap<String, Cls> classes = new HashMap<>();
    /** proto 签名 → [类描述符, 方法名] 列表 */
    private final HashMap<String, ArrayList<String[]>> hits = new HashMap<>();

    static DexIndex build(String apkPath, String[] splits) {
        DexIndex idx = new DexIndex();
        ArrayList<String> paths = new ArrayList<>();
        if (apkPath != null) paths.add(apkPath);
        if (splits != null) {
            for (String s : splits) {
                if (s != null && !paths.contains(s)) paths.add(s);
            }
        }
        for (String p : paths) {
            ZipFile zf = null;
            try {
                zf = new ZipFile(p);
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (!n.startsWith("classes") || !n.endsWith(".dex")) continue;
                    byte[] d = null;
                    InputStream in = null;
                    try {
                        in = zf.getInputStream(e);
                        d = readAll(in);
                    } finally {
                        if (in != null) try { in.close(); } catch (Throwable ignored) {}
                    }
                    idx.parseDex(d);
                }
            } catch (Throwable ignored) {
            } finally {
                if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
            }
        }
        return idx;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private void parseDex(byte[] d) {
        if (d == null || d.length < 0x70) return;
        int stringIdsSize = u4(d, 0x38), stringIdsOff = u4(d, 0x3C);
        int typeIdsSize = u4(d, 0x40), typeIdsOff = u4(d, 0x44);
        int protoIdsSize = u4(d, 0x48), protoIdsOff = u4(d, 0x4C);
        int fieldIdsSize = u4(d, 0x50), fieldIdsOff = u4(d, 0x54);
        int methodIdsSize = u4(d, 0x58), methodIdsOff = u4(d, 0x5C);
        int classDefsSize = u4(d, 0x60), classDefsOff = u4(d, 0x64);

        // 类型描述符表
        String[] types = new String[typeIdsSize];
        HashMap<Integer, String> strCache = new HashMap<>();
        for (int i = 0; i < typeIdsSize; i++) {
            int descIdx = u4(d, typeIdsOff + i * 4);
            types[i] = str(d, stringIdsOff, descIdx, strCache);
        }
        // proto 签名表
        String[] protos = new String[protoIdsSize];
        for (int i = 0; i < protoIdsSize; i++) {
            int off = protoIdsOff + i * 12;
            int retIdx = u4(d, off + 4);
            int paramsOff = u4(d, off + 8);
            StringBuilder sb = new StringBuilder("(");
            if (paramsOff != 0) {
                int n = u4(d, paramsOff);
                for (int k = 0; k < n; k++) sb.append(types[u2(d, paramsOff + 4 + k * 2)]);
            }
            sb.append(')').append(types[retIdx]);
            protos[i] = sb.toString();
        }
        // 类定义：名字 / 父类 / 访问标志
        for (int i = 0; i < classDefsSize; i++) {
            int off = classDefsOff + i * 32;
            int clsIdx = u4(d, off);
            int access = u4(d, off + 4);
            int superIdx = u4(d, off + 8);
            String name = types[clsIdx];
            Cls c = classes.get(name);
            if (c == null) {
                c = new Cls(name);
                classes.put(name, c);
            }
            c.access = access;
            c.superName = (superIdx == 0xFFFFFFFF) ? null : types[superIdx];
        }
        // 字段类型
        for (int i = 0; i < fieldIdsSize; i++) {
            int off = fieldIdsOff + i * 8;
            int clsIdx = u2(d, off);
            int typeIdx = u2(d, off + 2);
            Cls c = classes.get(types[clsIdx]);
            if (c != null) c.fieldTypes.add(types[typeIdx]);
        }
        // 方法：只记录探针签名
        for (int i = 0; i < methodIdsSize; i++) {
            int off = methodIdsOff + i * 8;
            int clsIdx = u2(d, off);
            int protoIdx = u2(d, off + 2);
            int nameIdx = u4(d, off + 4);
            String proto = protos[protoIdx];
            boolean probe = PROBES.contains(proto);
            if (!probe && !"()I".equals(proto)) continue;
            String nm = str(d, stringIdsOff, nameIdx, strCache);
            if (!probe && !"getCount".equals(nm)) continue;
            String clsName = types[clsIdx];
            ArrayList<String[]> l = hits.get(proto);
            if (l == null) {
                l = new ArrayList<>();
                hits.put(proto, l);
            }
            l.add(new String[]{clsName, nm});
        }
    }

    private static String str(byte[] d, int stringIdsOff, int idx, HashMap<Integer, String> cache) {
        String s = cache.get(idx);
        if (s != null) return s;
        int off = u4(d, stringIdsOff + idx * 4);
        int p = off;
        // 跳过 uleb128 长度
        int b = d[p++] & 0xff;
        while ((b & 0x80) != 0) b = d[p++] & 0xff;
        int start = p;
        while (p < d.length && d[p] != 0) p++;
        s = new String(d, start, p - start, java.nio.charset.StandardCharsets.UTF_8);
        cache.put(idx, s);
        return s;
    }

    private static int u4(byte[] d, int off) {
        return (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8)
                | ((d[off + 2] & 0xff) << 16) | ((d[off + 3] & 0xff) << 24);
    }

    private static int u2(byte[] d, int off) {
        return (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
    }

    // ---------------- 查询 ----------------

    Cls cls(String descriptor) {
        return classes.get(descriptor);
    }

    java.util.Collection<Cls> all() {
        return classes.values();
    }

    ArrayList<String[]> hits(String proto) {
        ArrayList<String[]> l = hits.get(proto);
        return l == null ? new ArrayList<>(0) : l;
    }

    /** 这个类里有没有指定签名的方法；有则返回方法名。 */
    String methodName(String cls, String proto) {
        ArrayList<String[]> l = hits.get(proto);
        if (l != null) {
            for (String[] h : l) {
                if (h[0].equals(cls)) return h[1];
            }
        }
        return null;
    }

    static String toName(String desc) {
        if (desc == null) return null;
        if (desc.startsWith("L") && desc.endsWith(";")) {
            desc = desc.substring(1, desc.length() - 1);
        }
        return desc.replace('/', '.');
    }
}
