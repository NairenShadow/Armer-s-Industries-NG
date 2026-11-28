package fr.armersindustries.ssng.iles;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import com.sk89q.jnbt.CompoundTag;
import com.sk89q.jnbt.NBTOutputStream;

import fr.armersindustries.ssng.core.SSNG;

/**
 * /schematique : verifier, visualiser puis coller un schematic sans WorldEdit.
 *
 * - verifier : taille, blocs, TNT, blocs inconnus du serveur, et blocs dont les donnees ne correspondent pas
 *   au bloc du serveur (meme identifiant, mais autre bloc : c'est ce qui donnait des TNT a la place de blocs de mods).
 * - apercu : contour en verre et blocs suspects en laine rouge, visibles par le joueur seul (rien n'est pose).
 * - coller : pose exactement la ou l'apercu etait, par lots, sans physique (pas de TNT allume, pas de sable qui tombe).
 *   Une copie de la zone est faite avant : /schematique annuler remet la zone comme avant.
 * - Au-dela du seuil (schematiques.seuil-gros, 500 000 blocs par defaut), le collage attend que plus personne
 *   ne soit connecte (ou le prochain demarrage). /schematique lancer pour forcer.
 */
public class Collages implements CommandExecutor, Listener {

    private static final String[] AIDE = {
        "&6/schematique liste &7: tes schematics (et les communes)",
        "&6/schematique verifier <nom> &7: contenu, TNT, blocs inconnus ou differents sur ce serveur",
        "&6/schematique apercu <nom> &7: contour et blocs suspects, visibles par toi seul",
        "&6/schematique apercu effacer &7: retire l'apercu",
        "&6/schematique coller [-a] [-t] &7: colle a l'endroit de l'apercu (-a sans l'air, -t sans les TNT)",
        "&6/schematique annuler &7: remet la zone comme avant ton dernier collage",
        "&6/schematique file &7: collages en attente (admins : file retirer <n>, lancer)"};

    private final IlesNG plugin;
    private final GestionIles iles;
    private final File fichierFile;
    private final List<Tache> file = new ArrayList<Tache>();
    private final Map<String, Apercu> apercus = new HashMap<String, Apercu>();
    /** joueur -> derniere tache terminee (pour annuler). */
    private final Map<String, Tache> dernieres = new HashMap<String, Tache>();
    private Tache courante;
    private Execution execution;
    private boolean forcer;
    private int verif;

    public Collages(IlesNG plugin, GestionIles iles) {
        this.plugin = plugin;
        this.iles = iles;
        this.fichierFile = new File(plugin.getDataFolder(), "collages.yml");
        charger();
        // regarde toutes les 5 s s'il y a un collage a lancer
        verif = Bukkit.getScheduler().scheduleSyncRepeatingTask(plugin, new Runnable() {
            public void run() {
                suivante();
            }
        }, 100L, 100L);
    }

    // ------------------------------------------------------------------ reglages

    private int seuil() {
        return plugin.getConfig().getInt("schematiques.seuil-gros", 500000);
    }

    private int parTick() {
        return Math.max(200, plugin.getConfig().getInt("schematiques.blocs-par-tick", 4000));
    }

    private static boolean admin(CommandSender s) {
        return !(s instanceof Player) || SSNG.admin(s);
    }

    // ------------------------------------------------------------------ fichiers

    private File racine() {
        File we = new File(plugin.getDataFolder().getParentFile(), "WorldEdit");
        return new File(we, "schematics");
    }

    private File dossierDe(String joueur) {
        return new File(new File(racine(), "joueurs"), joueur);
    }

    private File commun() {
        return new File(racine(), "commun");
    }

    private static String cle(String s) {
        return s.toLowerCase(Locale.ROOT).replace(".schematic", "").replace(" ", "").replace("_", "");
    }

    static String affiche(File f) {
        String n = f.getName();
        if (n.toLowerCase(Locale.ROOT).endsWith(".schematic")) {
            n = n.substring(0, n.length() - 10);
        }
        return n.replace(' ', '_');
    }

    private static File trouver(File dossier, String demande) {
        if (dossier == null || !dossier.isDirectory()) {
            return null;
        }
        File[] l = dossier.listFiles();
        if (l == null) {
            return null;
        }
        String k = cle(demande);
        for (File f : l) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".schematic") && cle(f.getName()).equals(k)) {
                return f;
            }
        }
        return null;
    }

    /** "nom" (dans ses fichiers puis les communs) ou, pour un admin, "joueur/nom" et "commun/nom". */
    private File fichier(CommandSender s, String demande) {
        if (demande.contains("..") || demande.contains("\\")) {
            return null;
        }
        int sl = demande.indexOf('/');
        if (sl > 0) {
            String qui = demande.substring(0, sl);
            String nom = demande.substring(sl + 1);
            if (nom.contains("/")) {
                return null;
            }
            if (qui.equalsIgnoreCase("commun")) {
                return trouver(commun(), nom);
            }
            return admin(s) ? trouver(dossierDe(qui), nom) : null;
        }
        File f = s instanceof Player ? trouver(dossierDe(s.getName()), demande) : null;
        return f != null ? f : trouver(commun(), demande);
    }

    // ------------------------------------------------------------------ commande

    public boolean onCommand(final CommandSender s, Command c, String label, final String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("aide")) {
            for (String l : AIDE) {
                SSNG.msg(s, l);
            }
            return true;
        }
        String sous = a[0].toLowerCase(Locale.ROOT);
        if (sous.equals("liste")) {
            liste(s);
        } else if (sous.equals("verifier") || sous.equals("vérifier")) {
            if (a.length < 2) {
                SSNG.msg(s, "&c/schematique verifier <nom>");
                return true;
            }
            final File f = fichier(s, joindre(a, 1));
            if (f == null) {
                SSNG.msg(s, "&cSchematic introuvable : " + joindre(a, 1));
                return true;
            }
            lireEnFond(s, f, new Suite() {
                public void avec(LectureSchematic l) {
                    verifier(s, l);
                }
            });
        } else if (sous.equals("apercu") || sous.equals("aperçu")) {
            if (!(s instanceof Player)) {
                SSNG.msg(s, "&cEn jeu seulement.");
                return true;
            }
            final Player p = (Player) s;
            if (a.length >= 2 && a[1].equalsIgnoreCase("effacer")) {
                effacer(p);
                SSNG.msg(p, "&7Apercu retire.");
                return true;
            }
            if (a.length < 2) {
                SSNG.msg(s, "&c/schematique apercu <nom>");
                return true;
            }
            final File f = fichier(s, joindre(a, 1));
            if (f == null) {
                SSNG.msg(s, "&cSchematic introuvable : " + joindre(a, 1));
                return true;
            }
            final Location ou = p.getLocation().getBlock().getLocation();
            lireEnFond(s, f, new Suite() {
                public void avec(LectureSchematic l) {
                    apercu(p, l, ou);
                }
            });
        } else if (sous.equals("coller")) {
            if (!(s instanceof Player)) {
                SSNG.msg(s, "&cEn jeu seulement.");
                return true;
            }
            coller((Player) s, a);
        } else if (sous.equals("annuler")) {
            annuler(s);
        } else if (sous.equals("file")) {
            if (a.length >= 3 && a[1].equalsIgnoreCase("retirer") && admin(s)) {
                retirer(s, a[2]);
            } else {
                afficherFile(s);
            }
        } else if (sous.equals("lancer")) {
            if (!admin(s)) {
                SSNG.msg(s, "&cReserve aux admins.");
                return true;
            }
            forcer = true;
            SSNG.msg(s, "&aLe prochain gros collage demarre maintenant, meme avec des joueurs connectes.");
            suivante();
        } else {
            for (String l : AIDE) {
                SSNG.msg(s, l);
            }
        }
        return true;
    }

    private static String joindre(String[] a, int depuis) {
        StringBuilder b = new StringBuilder();
        for (int i = depuis; i < a.length; i++) {
            if (b.length() > 0) {
                b.append(' ');
            }
            b.append(a[i]);
        }
        return b.toString();
    }

    private interface Suite {
        void avec(LectureSchematic l);
    }

    /** Lit le fichier hors du fil principal (0,5 s pour 6 millions de cases), puis revient sur le fil principal. */
    private void lireEnFond(final CommandSender s, final File f, final Suite suite) {
        SSNG.msg(s, "&7Lecture de " + affiche(f) + "...");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, new Runnable() {
            public void run() {
                try {
                    final LectureSchematic l = LectureSchematic.lire(f);
                    Bukkit.getScheduler().runTask(plugin, new Runnable() {
                        public void run() {
                            suite.avec(l);
                        }
                    });
                } catch (final Throwable e) {
                    Bukkit.getScheduler().runTask(plugin, new Runnable() {
                        public void run() {
                            SSNG.msg(s, "&cFichier illisible : " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------------ liste

    private void liste(CommandSender s) {
        if (s instanceof Player) {
            lister(s, "&6Tes schematics :", dossierDe(s.getName()));
        }
        lister(s, "&6Schematics communes :", commun());
        SSNG.msg(s, "&7Gros collage au-dela de &e" + seuil() + " &7blocs : attend que le serveur soit vide.");
    }

    private void lister(CommandSender s, String titre, File d) {
        SSNG.msg(s, titre);
        File[] l = d.listFiles();
        int n = 0;
        if (l != null) {
            for (File f : l) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".schematic")) {
                    SSNG.msg(s, " &f" + affiche(f) + " &8(" + (f.length() / 1024) + " Ko)");
                    n++;
                }
            }
        }
        if (n == 0) {
            SSNG.msg(s, " &8aucune");
        }
    }

    // ------------------------------------------------------------------ verification

    /** Resultat de l'analyse d'un schematic face aux blocs du serveur. */
    private final class Analyse {
        int pleins;
        int tnt;
        int inconnus;
        int incoherents;
        final LinkedHashMap<Integer, Integer> repartition;
        final Map<Integer, Integer> parInconnu = new LinkedHashMap<Integer, Integer>();
        final Map<String, Integer> parIncoherence = new LinkedHashMap<String, Integer>();
        final List<Integer> suspects = new ArrayList<Integer>();

        Analyse(LectureSchematic l, World w) {
            repartition = l.repartition();
            for (Map.Entry<Integer, Integer> e : repartition.entrySet()) {
                int id = e.getKey().intValue();
                if (id == 0) {
                    continue;
                }
                pleins += e.getValue().intValue();
                if (id == 46) {
                    tnt += e.getValue().intValue();
                } else if (!connu(id)) {
                    inconnus += e.getValue().intValue();
                    parInconnu.put(Integer.valueOf(id), e.getValue());
                }
            }
            for (CompoundTag t : l.entitesBlocs) {
                int[] p = position(t);
                if (p == null || p[0] < 0 || p[1] < 0 || p[2] < 0 || p[0] >= l.largeur || p[1] >= l.hauteur || p[2] >= l.longueur) {
                    continue;
                }
                int i = l.index(p[0], p[1], p[2]);
                int id = l.id(i);
                String attendu = LectureSchematic.nomEntite(t);
                String serveur = entiteDuBloc(w, id, l.donnee(i));
                if (serveur != null && !serveur.equals(attendu)) {
                    incoherents++;
                    String k = "id " + id + " : " + attendu + " -> " + serveur;
                    Integer n = parIncoherence.get(k);
                    parIncoherence.put(k, Integer.valueOf(n == null ? 1 : n.intValue() + 1));
                    if (suspects.size() < 1500) {
                        suspects.add(Integer.valueOf(i));
                    }
                }
            }
            // positions des TNT et des blocs inconnus, pour l'apercu
            if (tnt > 0 || inconnus > 0) {
                int v = l.volume();
                for (int i = 0; i < v && suspects.size() < 1500; i++) {
                    int id = l.id(i);
                    if (id == 46 || (id != 0 && parInconnu.containsKey(Integer.valueOf(id)))) {
                        suspects.add(Integer.valueOf(i));
                    }
                }
            }
        }
    }

    private static String nomBloc(int id) {
        Material m = Material.getMaterial(id);
        return m == null ? "bloc " + id : m.name().toLowerCase(Locale.ROOT) + " (" + id + ")";
    }

    private void verifier(CommandSender s, LectureSchematic l) {
        World w = s instanceof Player ? ((Player) s).getWorld() : Bukkit.getWorlds().get(0);
        Analyse an = new Analyse(l, w);
        SSNG.msg(s, "&6=== " + affiche(l.fichier) + " ===");
        SSNG.msg(s, "&7Taille : &f" + l.largeur + " x " + l.hauteur + " x " + l.longueur + " &7(" + l.volume() + " cases)");
        SSNG.msg(s, "&7Blocs pleins : &f" + an.pleins + (an.pleins > seuil()
                ? " &c(gros collage : attendra un serveur vide)" : " &a(collage immediat)"));
        SSNG.msg(s, "&7Donnees de blocs (coffres, machines...) : &f" + l.entitesBlocs.size());
        int n = 0;
        StringBuilder top = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : an.repartition.entrySet()) {
            if (e.getKey().intValue() == 0) {
                continue;
            }
            if (n++ >= 6) {
                break;
            }
            top.append(n == 1 ? "" : "&7, ").append("&f").append(nomBloc(e.getKey().intValue())).append(" &8x").append(e.getValue());
        }
        SSNG.msg(s, "&7Principaux blocs : " + top);
        boolean ok = true;
        if (an.tnt > 0) {
            ok = false;
            SSNG.msg(s, "&c" + an.tnt + " TNT &7dans le fichier. Si tu n'en as pas pose, c'est un bloc d'un autre serveur : colle avec &f-t&7.");
        }
        if (an.inconnus > 0) {
            ok = false;
            StringBuilder b = new StringBuilder();
            int k = 0;
            for (Map.Entry<Integer, Integer> e : an.parInconnu.entrySet()) {
                if (k++ >= 6) {
                    b.append("&7...");
                    break;
                }
                b.append("&f").append(e.getKey()).append(" &8x").append(e.getValue()).append(" ");
            }
            SSNG.msg(s, "&c" + an.inconnus + " blocs inconnus &7du serveur (ils ne seront pas poses) : " + b);
        }
        if (an.incoherents > 0) {
            ok = false;
            SSNG.msg(s, "&c" + an.incoherents + " blocs differents sur ce serveur &7(meme numero, autre bloc). Leurs donnees ne seront pas appliquees :");
            int k = 0;
            for (Map.Entry<String, Integer> e : an.parIncoherence.entrySet()) {
                if (k++ >= 5) {
                    break;
                }
                SSNG.msg(s, " &8- &7" + e.getKey() + " &8x" + e.getValue());
            }
        }
        if (ok) {
            SSNG.msg(s, "&aAucun bloc suspect : le fichier correspond aux blocs du serveur.");
        } else {
            SSNG.msg(s, "&7Fais &f/schematique apercu " + affiche(l.fichier) + " &7pour voir ou sont les blocs suspects (laine rouge).");
        }
    }

    // ------------------------------------------------------------------ apercu (blocs fantomes, cote client)

    private static final class Apercu {
        LectureSchematic lecture;
        Location min;
        final List<Location> fantomes = new ArrayList<Location>();
    }

    private void apercu(Player p, LectureSchematic l, Location ou) {
        if (!p.isOnline()) {
            return;
        }
        effacer(p);
        Apercu ap = new Apercu();
        ap.lecture = l;
        ap.min = ou.clone().add(l.decalX, l.decalY, l.decalZ);
        int x0 = ap.min.getBlockX();
        int y0 = ap.min.getBlockY();
        int z0 = ap.min.getBlockZ();
        int x1 = x0 + l.largeur - 1;
        int y1 = y0 + l.hauteur - 1;
        int z1 = z0 + l.longueur - 1;
        World w = ou.getWorld();
        // les 12 aretes du contour, en verre
        for (int x = x0; x <= x1; x++) {
            fantome(p, ap, w, x, y0, z0, 20, 0);
            fantome(p, ap, w, x, y0, z1, 20, 0);
            fantome(p, ap, w, x, y1, z0, 20, 0);
            fantome(p, ap, w, x, y1, z1, 20, 0);
        }
        for (int z = z0; z <= z1; z++) {
            fantome(p, ap, w, x0, y0, z, 20, 0);
            fantome(p, ap, w, x1, y0, z, 20, 0);
            fantome(p, ap, w, x0, y1, z, 20, 0);
            fantome(p, ap, w, x1, y1, z, 20, 0);
        }
        for (int y = y0; y <= y1; y++) {
            fantome(p, ap, w, x0, y, z0, 20, 0);
            fantome(p, ap, w, x1, y, z0, 20, 0);
            fantome(p, ap, w, x0, y, z1, 20, 0);
            fantome(p, ap, w, x1, y, z1, 20, 0);
        }
        Analyse an = new Analyse(l, w);
        for (Integer i : an.suspects) {
            fantome(p, ap, w, x0 + l.x(i.intValue()), y0 + l.y(i.intValue()), z0 + l.z(i.intValue()), 35, 14);
        }
        apercus.put(p.getName(), ap);
        SSNG.msg(p, "&aApercu de " + affiche(l.fichier) + " : &7contour en verre de &f" + x0 + " " + y0 + " " + z0
                + " &7a &f" + x1 + " " + y1 + " " + z1 + "&7. Visible par toi seul, rien n'est pose.");
        if (!an.suspects.isEmpty()) {
            SSNG.msg(p, "&c" + an.suspects.size() + (an.suspects.size() >= 1500 ? "+" : "")
                    + " blocs suspects &7en laine rouge (TNT, blocs inconnus ou differents).");
        }
        if (y0 < 0 || y1 > 255) {
            SSNG.msg(p, "&cAttention : le schematic depasse le haut ou le bas du monde a cet endroit.");
        }
        SSNG.msg(p, "&7Deplace-toi et refais &f/schematique apercu &7pour le bouger, puis &f/schematique coller&7.");
    }

    private static void fantome(Player p, Apercu ap, World w, int x, int y, int z, int id, int donnee) {
        if (y < 0 || y > 255) {
            return;
        }
        Location l = new Location(w, x, y, z);
        p.sendBlockChange(l, id, (byte) donnee);
        ap.fantomes.add(l);
    }

    private void effacer(Player p) {
        Apercu ap = apercus.remove(p.getName());
        if (ap == null || !p.isOnline()) {
            return;
        }
        for (Location l : ap.fantomes) {
            if (l.getWorld().equals(p.getWorld())) {
                Block b = l.getBlock();
                p.sendBlockChange(l, b.getTypeId(), b.getData());
            }
        }
    }

    @EventHandler
    public void quitter(PlayerQuitEvent e) {
        apercus.remove(e.getPlayer().getName());
    }

    // ------------------------------------------------------------------ coller

    private void coller(Player p, String[] a) {
        Apercu ap = apercus.get(p.getName());
        if (ap == null) {
            SSNG.msg(p, "&cFais d'abord &f/schematique apercu <nom> &cpour choisir l'endroit.");
            return;
        }
        if (!ap.min.getWorld().equals(p.getWorld())) {
            SSNG.msg(p, "&cL'apercu est dans un autre monde.");
            return;
        }
        boolean sansAir = false;
        boolean sansTnt = false;
        for (int i = 1; i < a.length; i++) {
            sansAir |= a[i].equalsIgnoreCase("-a");
            sansTnt |= a[i].equalsIgnoreCase("-t");
        }
        LectureSchematic l = ap.lecture;
        int x0 = ap.min.getBlockX();
        int y0 = ap.min.getBlockY();
        int z0 = ap.min.getBlockZ();
        if (y0 < 0 || y0 + l.hauteur - 1 > 255) {
            SSNG.msg(p, "&cLe schematic depasse le haut ou le bas du monde : deplace l'apercu.");
            return;
        }
        if (!admin(p)) {
            String refus = refusIle(p, x0, z0, x0 + l.largeur - 1, z0 + l.longueur - 1);
            if (refus != null) {
                SSNG.msg(p, "&c" + refus);
                return;
            }
        }
        int pleins = l.blocsPleins();
        boolean gros = pleins > seuil();
        if (gros && !admin(p)) {
            SSNG.msg(p, "&cCe schematic fait " + pleins + " blocs (plus de " + seuil() + ") : demande a un admin de le coller.");
            return;
        }
        Tache t = new Tache();
        t.id = System.currentTimeMillis();
        t.fichier = l.fichier.getPath();
        t.monde = p.getWorld().getName();
        t.x = x0;
        t.y = y0;
        t.z = z0;
        t.sansAir = sansAir;
        t.sansTnt = sansTnt;
        t.demandeur = p.getName();
        t.gros = gros;
        t.blocs = pleins;
        t.avant = new File(new File(plugin.getDataFolder(), "collages"), "avant-" + t.id + ".schematic").getPath();
        effacer(p);
        file.add(t);
        sauver();
        if (gros) {
            SSNG.msg(p, "&eGros collage (" + pleins + " blocs) mis en attente. &7Il partira quand plus personne n'est connecte, ou au prochain demarrage.");
            SSNG.msg(p, "&7Pour le lancer tout de suite : &f/schematique lancer&7 (deconseille avec des joueurs).");
        } else {
            SSNG.msg(p, "&aCollage de " + affiche(l.fichier) + " lance (" + pleins + " blocs).");
        }
        suivante();
    }

    /** Pour un joueur : toute la zone doit etre sur une seule ile du monde Build ou il a le droit WorldEdit. */
    private String refusIle(Player p, int x0, int z0, int x1, int z1) {
        World w = p.getWorld();
        if (plugin.type(w) != IlesNG.TypeMonde.BUILD) {
            return "Tu ne peux coller que sur ton ile, dans le monde Build.";
        }
        Ile i = iles.ileA(new Location(w, x0, 64, z0));
        if (i == null || i != iles.ileA(new Location(w, x1, 64, z0)) || i != iles.ileA(new Location(w, x0, 64, z1))
                || i != iles.ileA(new Location(w, x1, 64, z1))) {
            return "Le schematic doit tenir entierement sur ton ile : deplace l'apercu.";
        }
        if (!iles.permission(p, i, "worldedit")) {
            return "Tu n'as pas le droit WorldEdit sur cette ile.";
        }
        return null;
    }

    // ------------------------------------------------------------------ annuler

    private void annuler(CommandSender s) {
        Tache d = dernieres.get(s.getName());
        if (d == null || d.annulation) {
            SSNG.msg(s, "&cAucun collage a annuler.");
            return;
        }
        File av = new File(d.avant);
        if (!av.isFile()) {
            SSNG.msg(s, "&cLa copie d'avant collage n'existe plus.");
            return;
        }
        Tache t = new Tache();
        t.id = System.currentTimeMillis();
        t.fichier = av.getPath();
        t.monde = d.monde;
        t.x = d.x;
        t.y = d.y;
        t.z = d.z;
        t.demandeur = s.getName();
        t.gros = d.gros;
        t.blocs = d.blocs;
        t.annulation = true;
        dernieres.remove(s.getName());
        file.add(t);
        sauver();
        SSNG.msg(s, "&aAnnulation lancee : la zone revient comme avant le collage" + (t.gros ? " (gros : attend un serveur vide)." : "."));
        suivante();
    }

    // ------------------------------------------------------------------ file d'attente

    private void afficherFile(CommandSender s) {
        if (courante != null) {
            SSNG.msg(s, "&6En cours : &f" + courante.resume() + " &7- " + (execution == null ? "demarrage" : execution.etat()));
        }
        if (file.isEmpty()) {
            SSNG.msg(s, "&7Aucun collage en attente.");
            return;
        }
        SSNG.msg(s, "&6En attente :");
        for (int i = 0; i < file.size(); i++) {
            SSNG.msg(s, " &e" + (i + 1) + ". &f" + file.get(i).resume());
        }
    }

    private void retirer(CommandSender s, String n) {
        try {
            Tache t = file.remove(Integer.parseInt(n) - 1);
            sauver();
            SSNG.msg(s, "&aRetire : " + t.resume());
        } catch (Exception e) {
            SSNG.msg(s, "&cNumero invalide.");
        }
    }

    /** Lance le prochain collage si rien ne tourne. Les gros attendent un serveur vide (ou /schematique lancer). */
    private void suivante() {
        if (courante != null || file.isEmpty()) {
            return;
        }
        boolean vide = Bukkit.getOnlinePlayers().length == 0;
        for (Iterator<Tache> it = file.iterator(); it.hasNext();) {
            Tache t = it.next();
            if (t.gros && !vide && !forcer) {
                continue;
            }
            it.remove();
            if (t.gros) {
                forcer = false;
            }
            demarrer(t);
            return;
        }
    }

    private void demarrer(Tache t) {
        World w = Bukkit.getWorld(t.monde);
        if (w == null) {
            plugin.getLogger().warning("[Collage] monde " + t.monde + " absent : " + t.resume() + " abandonne.");
            sauver();
            return;
        }
        courante = t;
        sauver();
        plugin.getLogger().info("[Collage] debut : " + t.resume());
        execution = new Execution(t, w);
        execution.lancer();
    }

    /** Fin (ou abandon) du collage en cours. */
    private void terminer(Tache t, String bilan) {
        plugin.getLogger().info("[Collage] fin : " + t.resume() + " - " + bilan);
        Player p = Bukkit.getPlayerExact(t.demandeur);
        if (p != null) {
            SSNG.msg(p, "&a" + (t.annulation ? "Annulation" : "Collage") + " termine : &7" + bilan);
            if (!t.annulation) {
                SSNG.msg(p, "&7Pour revenir en arriere : &f/schematique annuler");
            }
        }
        if (!t.annulation) {
            dernieres.put(t.demandeur, t);
        }
        courante = null;
        execution = null;
        sauver();
        suivante();
    }

    /** A l'arret du serveur : le collage en cours reste en tete de file et reprendra au demarrage. */
    public void arreter() {
        Bukkit.getScheduler().cancelTask(verif);
        if (execution != null) {
            execution.stopper();
        }
        if (courante != null) {
            file.add(0, courante);
            courante = null;
        }
        sauver();
    }

    // ------------------------------------------------------------------ execution par lots

    private final class Execution implements Runnable {
        final Tache t;
        final World w;
        LectureSchematic l;
        LectureSchematic.Copie copie;
        int phase;          // 0 lecture, 1 copie avant, 2 ecriture copie, 3 blocs, 4 donnees de blocs
        int i;
        int poses;
        int ignores;
        int erreurs;
        int donnees;
        int incoherents;
        int dernierPourcent = -1;
        int tache = -1;
        Map<String, CompoundTag> entites;
        Iterator<CompoundTag> itEntites;

        Execution(Tache t, World w) {
            this.t = t;
            this.w = w;
        }

        void lancer() {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, new Runnable() {
                public void run() {
                    try {
                        final LectureSchematic lu = LectureSchematic.lire(new File(t.fichier));
                        Bukkit.getScheduler().runTask(plugin, new Runnable() {
                            public void run() {
                                if (execution != Execution.this) {
                                    return;
                                }
                                l = lu;
                                // copie avant collage, sauf pour une annulation ou si elle existe deja (reprise apres redemarrage)
                                phase = t.annulation || new File(t.avant).isFile() ? 3 : 1;
                                if (phase == 1) {
                                    copie = new LectureSchematic.Copie(l.largeur, l.hauteur, l.longueur);
                                }
                                i = 0;
                                tache = Bukkit.getScheduler().scheduleSyncRepeatingTask(plugin, Execution.this, 1L, 1L);
                            }
                        });
                    } catch (final Throwable e) {
                        Bukkit.getScheduler().runTask(plugin, new Runnable() {
                            public void run() {
                                terminer(t, "fichier illisible (" + e.getMessage() + "), rien n'a ete pose");
                            }
                        });
                    }
                }
            });
        }

        void stopper() {
            if (tache >= 0) {
                Bukkit.getScheduler().cancelTask(tache);
                tache = -1;
            }
        }

        String etat() {
            if (l == null) {
                return "lecture du fichier";
            }
            int v = l.volume();
            switch (phase) {
                case 1:
                    return "copie de la zone avant collage " + (100L * i / v) + " %";
                case 2:
                    return "enregistrement de la copie";
                case 3:
                    return "pose des blocs " + (100L * i / v) + " %";
                default:
                    return "donnees des coffres et machines";
            }
        }

        public void run() {
            long fin = System.nanoTime() + 40000000L; // jamais plus de 40 ms par tick
            int budget = parTick();
            int v = l.volume();
            if (phase == 1) {
                int n = 0;
                while (i < v && n < budget * 2 && System.nanoTime() < fin) {
                    Block b = w.getBlockAt(t.x + l.x(i), t.y + l.y(i), t.z + l.z(i));
                    copie.mettre(i, b.getTypeId(), b.getData());
                    i++;
                    n++;
                }
                if (i >= v) {
                    phase = 2;
                    stopper();
                    final LectureSchematic.Copie c = copie;
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, new Runnable() {
                        public void run() {
                            String err = null;
                            try {
                                c.ecrire(new File(t.avant));
                            } catch (Throwable e) {
                                err = e.getMessage();
                            }
                            final String e2 = err;
                            Bukkit.getScheduler().runTask(plugin, new Runnable() {
                                public void run() {
                                    if (execution != Execution.this) {
                                        return;
                                    }
                                    if (e2 != null) {
                                        terminer(t, "copie d'avant collage impossible (" + e2 + "), rien n'a ete pose");
                                        return;
                                    }
                                    copie = null;
                                    phase = 3;
                                    i = 0;
                                    tache = Bukkit.getScheduler().scheduleSyncRepeatingTask(plugin, Execution.this, 1L, 1L);
                                }
                            });
                        }
                    });
                }
                return;
            }
            if (phase == 3) {
                int n = 0;
                int vus = 0;
                while (i < v && n < budget && vus < budget * 8 && System.nanoTime() < fin) {
                    int id = l.id(i);
                    vus++;
                    if ((id == 0 && t.sansAir) || (id == 46 && t.sansTnt)) {
                        i++;
                        continue;
                    }
                    if (id != 0 && !connu(id)) {
                        ignores++;
                        i++;
                        continue;
                    }
                    int x = t.x + l.x(i);
                    int y = t.y + l.y(i);
                    int z = t.z + l.z(i);
                    try {
                        Block b = w.getBlockAt(x, y, z);
                        if (b.getTypeId() != id || b.getData() != l.donnee(i)) {
                            b.setTypeIdAndData(id, (byte) l.donnee(i), false);
                        }
                        poses++;
                    } catch (Throwable e) {
                        if (erreurs++ < 5) {
                            plugin.getLogger().warning("[Collage] bloc " + id + " en " + x + " " + y + " " + z + " refuse : " + e);
                        }
                    }
                    n++;
                    i++;
                }
                progression(i, v);
                if (i >= v) {
                    phase = 4;
                    entites = null;
                    itEntites = l.entitesBlocs.iterator();
                }
                return;
            }
            if (phase == 4) {
                int n = 0;
                while (itEntites.hasNext() && n < 200 && System.nanoTime() < fin) {
                    CompoundTag e = itEntites.next();
                    n++;
                    appliquer(e);
                }
                if (!itEntites.hasNext()) {
                    stopper();
                    StringBuilder b = new StringBuilder();
                    b.append(poses).append(" blocs poses, ").append(donnees).append(" coffres/machines remplis");
                    if (ignores > 0) {
                        b.append(", ").append(ignores).append(" blocs inconnus ignores");
                    }
                    if (incoherents > 0) {
                        b.append(", ").append(incoherents).append(" donnees non appliquees (bloc different sur ce serveur)");
                    }
                    if (erreurs > 0) {
                        b.append(", ").append(erreurs).append(" erreurs (voir la console)");
                    }
                    terminer(t, b.toString());
                }
            }
        }

        private void progression(int fait, int total) {
            int pc = (int) (100L * fait / Math.max(1, total));
            if (pc / 10 != dernierPourcent / 10) {
                dernierPourcent = pc;
                if (t.gros) {
                    plugin.getLogger().info("[Collage] " + t.resume() + " : " + pc + " %");
                }
                Player p = Bukkit.getPlayerExact(t.demandeur);
                if (p != null && pc > 0 && pc < 100) {
                    SSNG.msg(p, "&7Collage : &e" + pc + " %");
                }
            }
        }

        private void appliquer(CompoundTag e) {
            int[] p = position(e);
            if (p == null || p[0] < 0 || p[1] < 0 || p[2] < 0 || p[0] >= l.largeur || p[1] >= l.hauteur || p[2] >= l.longueur) {
                return;
            }
            int i2 = l.index(p[0], p[1], p[2]);
            int id = l.id(i2);
            if (id == 0 || !connu(id) || (id == 46 && t.sansTnt)) {
                return;
            }
            int x = t.x + p[0];
            int y = t.y + p[1];
            int z = t.z + p[2];
            try {
                Object monde = handle(w);
                Object te = monde.getClass().getMethod("func_72796_p", int.class, int.class, int.class).invoke(monde, x, y, z);
                if (te == null) {
                    return;
                }
                String serveur = nomEntite(te.getClass());
                if (serveur != null && !serveur.equals(LectureSchematic.nomEntite(e))) {
                    incoherents++;
                    return;
                }
                Object tag = versNms(e);
                Method setInt = tag.getClass().getMethod("func_74768_a", String.class, int.class);
                setInt.invoke(tag, "x", x);
                setInt.invoke(tag, "y", y);
                setInt.invoke(tag, "z", z);
                Method lire = methode(te.getClass(), "func_70307_a", tag.getClass());
                lire.invoke(te, tag);
                try {
                    methode(te.getClass(), "func_70296_d").invoke(te);
                } catch (Throwable ignore) {
                    // pas grave
                }
                try {
                    monde.getClass().getMethod("func_72845_h", int.class, int.class, int.class).invoke(monde, x, y, z);
                } catch (Throwable ignore) {
                    // le client recevra les donnees au prochain chargement du chunk
                }
                donnees++;
            } catch (Throwable ex) {
                if (erreurs++ < 5) {
                    plugin.getLogger().warning("[Collage] donnees du bloc " + id + " en " + x + " " + y + " " + z + " non appliquees : " + ex);
                }
            }
        }
    }

    private static int[] position(CompoundTag t) {
        Object x = t.getValue().get("x");
        Object y = t.getValue().get("y");
        Object z = t.getValue().get("z");
        if (!(x instanceof com.sk89q.jnbt.IntTag) || !(y instanceof com.sk89q.jnbt.IntTag) || !(z instanceof com.sk89q.jnbt.IntTag)) {
            return null;
        }
        return new int[] {((com.sk89q.jnbt.IntTag) x).getValue().intValue(), ((com.sk89q.jnbt.IntTag) y).getValue().intValue(),
            ((com.sk89q.jnbt.IntTag) z).getValue().intValue()};
    }

    // ------------------------------------------------------------------ acces au jeu (reflexion, noms remappes par MCPC)

    private boolean[] connus;
    private Map<Class<?>, String> nomsEntites;
    private boolean nmsHs;

    /** Le serveur connait-il ce bloc ? (liste des blocs du jeu, mods compris) */
    private boolean connu(int id) {
        if (id <= 0 || id >= 4096) {
            return id == 0;
        }
        if (connus == null) {
            connus = new boolean[4096];
            try {
                Class<?> cb = Class.forName("net.minecraft.block.Block");
                Object[] liste = (Object[]) cb.getField("field_71973_m").get(null);
                for (int k = 0; k < liste.length && k < 4096; k++) {
                    connus[k] = liste[k] != null;
                }
            } catch (Throwable e) {
                plugin.getLogger().warning("[Collage] liste des blocs du jeu illisible (" + e + ") : verification par Material.");
                for (int k = 1; k < 4096; k++) {
                    Material m = Material.getMaterial(k);
                    connus[k] = m != null && m.isBlock();
                }
            }
        }
        return connus[id];
    }

    /** Nom de la donnee de bloc que le serveur cree pour ce bloc (ex. "Chest"), ou null si aucune / inconnu. */
    private String entiteDuBloc(World w, int id, int donnee) {
        if (nmsHs || id <= 0 || !connu(id)) {
            return null;
        }
        try {
            Class<?> cb = Class.forName("net.minecraft.block.Block");
            Object bloc = ((Object[]) cb.getField("field_71973_m").get(null))[id];
            if (bloc == null || !((Boolean) bloc.getClass().getMethod("hasTileEntity", int.class).invoke(bloc, donnee)).booleanValue()) {
                return null;
            }
            Object monde = handle(w);
            Method creer = null;
            for (Method m : bloc.getClass().getMethods()) {
                if (m.getName().equals("createTileEntity") && m.getParameterTypes().length == 2 && m.getParameterTypes()[1] == int.class) {
                    creer = m;
                    break;
                }
            }
            if (creer == null) {
                return null;
            }
            Object te = creer.invoke(bloc, monde, donnee);
            return te == null ? null : nomEntite(te.getClass());
        } catch (Throwable e) {
            // un bloc de mod peut planter ici (classe absente) : on le signale comme different
            return "(" + e.getClass().getSimpleName() + ")";
        }
    }

    @SuppressWarnings("unchecked")
    private String nomEntite(Class<?> c) {
        if (nomsEntites == null) {
            try {
                Class<?> cte = Class.forName("net.minecraft.tileentity.TileEntity");
                Field f = cte.getDeclaredField("field_70323_b");
                f.setAccessible(true);
                nomsEntites = (Map<Class<?>, String>) f.get(null);
            } catch (Throwable e) {
                nmsHs = true;
                plugin.getLogger().warning("[Collage] noms des donnees de blocs illisibles : " + e);
                nomsEntites = new HashMap<Class<?>, String>();
            }
        }
        return nomsEntites.get(c);
    }

    private static Object handle(World w) throws Exception {
        return w.getClass().getMethod("getHandle").invoke(w);
    }

    private static Method methode(Class<?> c, String nom, Class<?>... types) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(nom, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException e) {
                // parent
            }
        }
        throw new NoSuchMethodException(nom);
    }

    /** Donnees WorldEdit (jnbt) -> donnees du jeu (NBTTagCompound), en passant par les octets. */
    private static Object versNms(CompoundTag t) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        NBTOutputStream out = new NBTOutputStream(o); // compresse en gzip lui-meme
        out.writeTag(new CompoundTag("", t.getValue()));
        out.close();
        Class<?> cst = Class.forName("net.minecraft.nbt.CompressedStreamTools");
        return cst.getMethod("func_74796_a", java.io.InputStream.class).invoke(null, new ByteArrayInputStream(o.toByteArray()));
    }

    // ------------------------------------------------------------------ sauvegarde de la file

    private static final class Tache {
        long id;
        String fichier;
        String monde;
        int x;
        int y;
        int z;
        boolean sansAir;
        boolean sansTnt;
        boolean gros;
        boolean annulation;
        int blocs;
        String demandeur;
        String avant = "";

        String resume() {
            return (annulation ? "annulation " : "") + affiche(new File(fichier)) + " (" + blocs + " blocs) par " + demandeur
                    + " en " + monde + " " + x + " " + y + " " + z + (gros ? " [gros]" : "");
        }

        void ecrire(ConfigurationSection s) {
            s.set("fichier", fichier);
            s.set("monde", monde);
            s.set("x", x);
            s.set("y", y);
            s.set("z", z);
            s.set("sans-air", sansAir);
            s.set("sans-tnt", sansTnt);
            s.set("gros", gros);
            s.set("annulation", annulation);
            s.set("blocs", blocs);
            s.set("demandeur", demandeur);
            s.set("avant", avant);
        }

        static Tache lire(long id, ConfigurationSection s) {
            Tache t = new Tache();
            t.id = id;
            t.fichier = s.getString("fichier");
            t.monde = s.getString("monde");
            t.x = s.getInt("x");
            t.y = s.getInt("y");
            t.z = s.getInt("z");
            t.sansAir = s.getBoolean("sans-air");
            t.sansTnt = s.getBoolean("sans-tnt");
            t.gros = s.getBoolean("gros");
            t.annulation = s.getBoolean("annulation");
            t.blocs = s.getInt("blocs");
            t.demandeur = s.getString("demandeur", "?");
            t.avant = s.getString("avant", "");
            return t;
        }
    }

    private void sauver() {
        YamlConfiguration y = new YamlConfiguration();
        List<Tache> l = new ArrayList<Tache>();
        if (courante != null) {
            l.add(courante);
        }
        l.addAll(file);
        for (Tache t : l) {
            t.ecrire(y.createSection("file." + t.id));
        }
        for (Map.Entry<String, Tache> e : dernieres.entrySet()) {
            e.getValue().ecrire(y.createSection("dernieres." + e.getKey()));
            y.set("dernieres." + e.getKey() + ".id", e.getValue().id);
        }
        try {
            y.save(fichierFile);
        } catch (Exception e) {
            plugin.getLogger().warning("[Collage] collages.yml non enregistre : " + e.getMessage());
        }
    }

    private void charger() {
        if (!fichierFile.isFile()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(fichierFile);
        ConfigurationSection f = y.getConfigurationSection("file");
        if (f != null) {
            for (String k : f.getKeys(false)) {
                try {
                    file.add(Tache.lire(Long.parseLong(k), f.getConfigurationSection(k)));
                } catch (Exception e) {
                    plugin.getLogger().warning("[Collage] entree " + k + " illisible dans collages.yml");
                }
            }
        }
        ConfigurationSection d = y.getConfigurationSection("dernieres");
        if (d != null) {
            for (String k : d.getKeys(false)) {
                ConfigurationSection s = d.getConfigurationSection(k);
                dernieres.put(k, Tache.lire(s.getLong("id"), s));
            }
        }
        if (!file.isEmpty()) {
            plugin.getLogger().info("[Collage] " + file.size() + " collage(s) en attente : ils partiront quand le serveur sera vide.");
        }
    }
}
