package fr.armersindustries.ssng.iles;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import com.sk89q.jnbt.ByteArrayTag;
import com.sk89q.jnbt.CompoundTag;
import com.sk89q.jnbt.IntTag;
import com.sk89q.jnbt.ListTag;
import com.sk89q.jnbt.NBTInputStream;
import com.sk89q.jnbt.NBTOutputStream;
import com.sk89q.jnbt.ShortTag;
import com.sk89q.jnbt.StringTag;
import com.sk89q.jnbt.Tag;

/**
 * Lecture legere d'un fichier .schematic (format MCEdit) : seulement les tableaux d'octets,
 * sans creer un objet par bloc comme le presse-papier WorldEdit. Un schematic de 6 millions
 * de cases tient ainsi en une quinzaine de Mo au lieu de plusieurs centaines.
 *
 * Index d'une case : (y * longueur + z) * largeur + x.
 */
public final class LectureSchematic {

    public final File fichier;
    public final int largeur;   // X
    public final int hauteur;   // Y
    public final int longueur;  // Z
    /** Decalage WorldEdit (//copy) : la position collee = position du joueur + decalage. */
    public final int decalX;
    public final int decalY;
    public final int decalZ;
    private final byte[] blocs;
    private final byte[] ajout;   // AddBlocks (identifiants > 255), peut etre null
    private final byte[] donnees;
    /** Donnees des blocs a inventaire ou machines (coffres, panneaux, machines de mods...). */
    public final List<CompoundTag> entitesBlocs;

    private LectureSchematic(File f, int l, int h, int lo, int dx, int dy, int dz,
                             byte[] b, byte[] a, byte[] d, List<CompoundTag> te) {
        this.fichier = f;
        this.largeur = l;
        this.hauteur = h;
        this.longueur = lo;
        this.decalX = dx;
        this.decalY = dy;
        this.decalZ = dz;
        this.blocs = b;
        this.ajout = a;
        this.donnees = d;
        this.entitesBlocs = te;
    }

    public static LectureSchematic lire(File f) throws IOException {
        NBTInputStream in = new NBTInputStream(new GZIPInputStream(new BufferedInputStream(new FileInputStream(f))));
        try {
            Tag t = in.readTag();
            if (!(t instanceof CompoundTag)) {
                throw new IOException("fichier schematic invalide");
            }
            Map<String, Tag> m = ((CompoundTag) t).getValue();
            if (!m.containsKey("Blocks") || !m.containsKey("Data")) {
                throw new IOException("pas de blocs dans ce fichier (format non MCEdit ?)");
            }
            int l = court(m, "Width");
            int h = court(m, "Height");
            int lo = court(m, "Length");
            byte[] b = ((ByteArrayTag) m.get("Blocks")).getValue();
            byte[] d = ((ByteArrayTag) m.get("Data")).getValue();
            byte[] a = m.get("AddBlocks") instanceof ByteArrayTag ? ((ByteArrayTag) m.get("AddBlocks")).getValue() : null;
            if (b.length < (long) l * h * lo || d.length < b.length) {
                throw new IOException("tailles incoherentes dans le fichier");
            }
            List<CompoundTag> te = new ArrayList<CompoundTag>();
            if (m.get("TileEntities") instanceof ListTag) {
                for (Tag x : ((ListTag) m.get("TileEntities")).getValue()) {
                    if (x instanceof CompoundTag) {
                        te.add((CompoundTag) x);
                    }
                }
            }
            return new LectureSchematic(f, l, h, lo, entier(m, "WEOffsetX"), entier(m, "WEOffsetY"), entier(m, "WEOffsetZ"), b, a, d, te);
        } finally {
            in.close();
        }
    }

    private static int court(Map<String, Tag> m, String k) throws IOException {
        Tag t = m.get(k);
        if (t instanceof ShortTag) {
            return ((ShortTag) t).getValue().shortValue() & 0xFFFF;
        }
        if (t instanceof IntTag) {
            return ((IntTag) t).getValue().intValue();
        }
        throw new IOException("champ " + k + " absent");
    }

    private static int entier(Map<String, Tag> m, String k) {
        Tag t = m.get(k);
        return t instanceof IntTag ? ((IntTag) t).getValue().intValue() : 0;
    }

    public int volume() {
        return largeur * hauteur * longueur;
    }

    public int index(int x, int y, int z) {
        return (y * longueur + z) * largeur + x;
    }

    /** Identifiant du bloc (AddBlocks : case paire = 4 bits bas, impaire = 4 bits hauts, comme WorldEdit). */
    public int id(int i) {
        int base = blocs[i] & 0xFF;
        if (ajout == null || (i >> 1) >= ajout.length) {
            return base;
        }
        int a = ajout[i >> 1];
        int haut = (i & 1) == 0 ? (a & 0x0F) : ((a & 0xF0) >> 4);
        return (haut << 8) | base;
    }

    public int donnee(int i) {
        return donnees[i] & 0x0F;
    }

    public int x(int i) {
        return i % largeur;
    }

    public int z(int i) {
        return (i / largeur) % longueur;
    }

    public int y(int i) {
        return i / (largeur * longueur);
    }

    /** Nombre de blocs par identifiant (air compris), du plus frequent au moins frequent. */
    public LinkedHashMap<Integer, Integer> repartition() {
        int[] n = new int[4096];
        int v = volume();
        for (int i = 0; i < v; i++) {
            n[id(i)]++;
        }
        List<int[]> l = new ArrayList<int[]>();
        for (int k = 0; k < n.length; k++) {
            if (n[k] > 0) {
                l.add(new int[] {k, n[k]});
            }
        }
        java.util.Collections.sort(l, new java.util.Comparator<int[]>() {
            public int compare(int[] a, int[] b) {
                return b[1] - a[1];
            }
        });
        LinkedHashMap<Integer, Integer> r = new LinkedHashMap<Integer, Integer>();
        for (int[] e : l) {
            r.put(Integer.valueOf(e[0]), Integer.valueOf(e[1]));
        }
        return r;
    }

    /** Blocs autres que l'air. */
    public int blocsPleins() {
        int c = 0;
        int v = volume();
        for (int i = 0; i < v; i++) {
            if ((blocs[i] & 0xFF) != 0 || id(i) != 0) {
                c++;
            }
        }
        return c;
    }

    /** Donnees de bloc par position "x,y,z" (coordonnees dans le schematic). */
    public Map<String, CompoundTag> entitesParPosition() {
        Map<String, CompoundTag> r = new HashMap<String, CompoundTag>();
        for (CompoundTag t : entitesBlocs) {
            Map<String, Tag> m = t.getValue();
            if (m.get("x") instanceof IntTag && m.get("y") instanceof IntTag && m.get("z") instanceof IntTag) {
                r.put(((IntTag) m.get("x")).getValue() + "," + ((IntTag) m.get("y")).getValue() + "," + ((IntTag) m.get("z")).getValue(), t);
            }
        }
        return r;
    }

    public static String nomEntite(CompoundTag t) {
        Tag id = t.getValue().get("id");
        return id instanceof StringTag ? ((StringTag) id).getValue() : "?";
    }

    // ------------------------------------------------------------------ sauvegarde "avant collage"

    /**
     * Copie d'une zone du monde, remplie case par case puis ecrite en .schematic (sans les donnees de blocs).
     * Sert a annuler un collage sans //undo.
     */
    public static final class Copie {
        public final int largeur;
        public final int hauteur;
        public final int longueur;
        final byte[] b;
        final byte[] a;
        final byte[] d;

        public Copie(int l, int h, int lo) {
            this.largeur = l;
            this.hauteur = h;
            this.longueur = lo;
            int v = l * h * lo;
            this.b = new byte[v];
            this.a = new byte[(v >> 1) + 1];
            this.d = new byte[v];
        }

        public int volume() {
            return largeur * hauteur * longueur;
        }

        public void mettre(int i, int id, int donnee) {
            b[i] = (byte) (id & 0xFF);
            int haut = (id >> 8) & 0x0F;
            if (haut != 0) {
                if ((i & 1) == 0) {
                    a[i >> 1] = (byte) ((a[i >> 1] & 0xF0) | haut);
                } else {
                    a[i >> 1] = (byte) ((a[i >> 1] & 0x0F) | (haut << 4));
                }
            }
            d[i] = (byte) (donnee & 0x0F);
        }

        public void ecrire(File f) throws IOException {
            Map<String, Tag> m = new HashMap<String, Tag>();
            m.put("Width", new ShortTag("Width", (short) largeur));
            m.put("Height", new ShortTag("Height", (short) hauteur));
            m.put("Length", new ShortTag("Length", (short) longueur));
            m.put("Materials", new StringTag("Materials", "Alpha"));
            m.put("Blocks", new ByteArrayTag("Blocks", b));
            m.put("AddBlocks", new ByteArrayTag("AddBlocks", a));
            m.put("Data", new ByteArrayTag("Data", d));
            m.put("WEOffsetX", new IntTag("WEOffsetX", 0));
            m.put("WEOffsetY", new IntTag("WEOffsetY", 0));
            m.put("WEOffsetZ", new IntTag("WEOffsetZ", 0));
            m.put("Entities", new ListTag("Entities", CompoundTag.class, new ArrayList<Tag>()));
            m.put("TileEntities", new ListTag("TileEntities", CompoundTag.class, new ArrayList<Tag>()));
            f.getParentFile().mkdirs();
            File tmp = new File(f.getPath() + ".tmp");
            // le NBTOutputStream de WorldEdit 5.6 compresse deja en gzip lui-meme
            NBTOutputStream out = new NBTOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)));
            try {
                out.writeTag(new CompoundTag("Schematic", m));
            } finally {
                out.close();
            }
            if (f.exists() && !f.delete()) {
                throw new IOException("impossible de remplacer " + f.getName());
            }
            if (!tmp.renameTo(f)) {
                throw new IOException("impossible d'ecrire " + f.getName());
            }
        }
    }
}
