package fr.armersindustries.ssng.core;

import java.io.DataOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;


/**
 * Shadow Radio et pages web dans le jeu, avec les paquets que le client NationsGUI connait deja :
 * - MusicPacket : le client joue un flux audio (MP3) depuis une adresse http(s). Adresse vide = arret.
 * - OpenUrlPacket : le client ouvre une page web, dans une fenetre du jeu (cible 1) ou dans son navigateur (cible 0).
 *
 * Le bloc Radio de NationsGUI n'accepte que les adresses de NationsGlory : Shadow Radio passe donc par /radio.
 * Reglages dans plugins/SSNG-Core/radio.yml (relu tout seul, modifiable a la main ou par /radio url).
 */
public class Diffusion implements CommandExecutor, Listener {

    private final SSNG plugin;
    private final ReseauNG reseau;
    private final File fichier;
    private YamlConfiguration conf;
    private long modifie = -1;
    /** joueurs qui ecoutent la radio */
    private final Set<String> auditeurs = new HashSet<String>();

    public Diffusion(SSNG plugin, ReseauNG reseau) {
        this.plugin = plugin;
        this.reseau = reseau;
        this.fichier = new File(plugin.getDataFolder(), "radio.yml");
        conf();
    }

    // ------------------------------------------------------------------ reglages

    private synchronized YamlConfiguration conf() {
        if (!fichier.exists()) {
            YamlConfiguration y = new YamlConfiguration();
            y.options().header("Shadow Radio\n"
                    + "url : adresse du flux audio MP3 (par exemple un flux AzuraCast ou Icecast :\n"
                    + "      https://ton-serveur/listen/shadowradio/radio.mp3). Les liens YouTube ne marchent pas :\n"
                    + "      ce ne sont pas des flux audio.\n"
                    + "volume : de 0 a 100.\n"
                    + "auto : true = la radio demarre toute seule pour chaque joueur qui se connecte (il peut la couper avec /radio).\n"
                    + "Modifie et enregistre : pris en compte a la prochaine commande /radio, sans redemarrer.");
            y.set("nom", "Shadow Radio");
            y.set("url", "");
            y.set("volume", 60);
            y.set("auto", false);
            try {
                fichier.getParentFile().mkdirs();
                y.save(fichier);
            } catch (Exception e) {
                plugin.getLogger().warning("radio.yml non cree : " + e.getMessage());
            }
        }
        if (conf == null || fichier.lastModified() != modifie) {
            conf = YamlConfiguration.loadConfiguration(fichier);
            modifie = fichier.lastModified();
        }
        return conf;
    }

    private String url() {
        return conf().getString("url", "").trim();
    }

    private String nom() {
        return conf().getString("nom", "Shadow Radio");
    }

    private double volume() {
        return Math.max(0, Math.min(100, conf().getInt("volume", 60))) / 100.0;
    }

    private static boolean admin(CommandSender s) {
        return !(s instanceof Player) || SSNG.admin(s);
    }

    /** Refuse les adresses qui ne peuvent pas etre un flux audio direct. */
    static String refusUrl(String u) {
        String l = u.toLowerCase(Locale.ROOT);
        if (!l.startsWith("http://") && !l.startsWith("https://")) {
            return "l'adresse doit commencer par http:// ou https://";
        }
        if (l.contains("youtube.com") || l.contains("youtu.be") || l.contains("spotify.com") || l.contains("deezer.com")) {
            return "YouTube, Spotify ou Deezer ne donnent pas de flux audio direct. Il faut un flux MP3 (AzuraCast, Icecast...)";
        }
        if (u.length() > 1000) {
            return "adresse trop longue";
        }
        return null;
    }

    // ------------------------------------------------------------------ paquets

    private void jouer(Player p, final String adresse, final double vol) {
        reseau.envoyer(p, "MusicPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(adresse);   // adresse (vide = arret)
                out.writeBoolean(false); // boucle
                out.writeDouble(vol);    // volume 0..1
                out.writeBoolean(false); // volume "lootbox" : non
                out.writeByte(9);        // domaine sonore : environnement
            }
        });
    }

    /** Ouvre une page web chez le joueur : dans une fenetre du jeu, ou dans son navigateur. */
    public void ouvrirPage(Player p, final String adresse, final boolean dansLeJeu) {
        reseau.envoyer(p, "OpenUrlPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(adresse);
                out.writeByte(dansLeJeu ? 1 : 0);
            }
        });
    }

    private void allumer(Player p) {
        String u = url();
        if (u.isEmpty()) {
            SSNG.msg(p, "&c" + nom() + " n'est pas encore reglee (adresse vide).");
            return;
        }
        auditeurs.add(p.getName());
        jouer(p, u, volume());
        SSNG.msg(p, "&d" + nom() + " &7allumee. &f/radio &7pour la couper.");
    }

    private void eteindre(Player p, boolean message) {
        auditeurs.remove(p.getName());
        jouer(p, "", 0);
        if (message) {
            SSNG.msg(p, "&7" + nom() + " coupee.");
        }
    }

    /** Relance le flux chez tous les auditeurs (apres un changement d'adresse ou de volume). */
    private void relancer() {
        String u = url();
        for (String n : new ArrayList<String>(auditeurs)) {
            Player p = Bukkit.getPlayerExact(n);
            if (p == null) {
                auditeurs.remove(n);
                continue;
            }
            jouer(p, "", 0);
            if (!u.isEmpty()) {
                jouer(p, u, volume());
            }
        }
    }

    // ------------------------------------------------------------------ commandes

    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (c.getName().equalsIgnoreCase("page")) {
            return page(s, a);
        }
        String sous = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (sous.equals("url") || sous.equals("volume") || sous.equals("auto") || sous.equals("nom")) {
            if (!admin(s)) {
                SSNG.msg(s, "&cReserve aux admins.");
                return true;
            }
            if (a.length < 2) {
                SSNG.msg(s, "&7Actuel : &f" + conf().getString(sous, ""));
                return true;
            }
            String v = joindre(a, 1);
            YamlConfiguration y = conf();
            if (sous.equals("url")) {
                String refus = refusUrl(v);
                if (refus != null) {
                    SSNG.msg(s, "&c" + refus + ".");
                    return true;
                }
                y.set("url", v);
            } else if (sous.equals("volume")) {
                try {
                    y.set("volume", Math.max(0, Math.min(100, Integer.parseInt(v))));
                } catch (NumberFormatException e) {
                    SSNG.msg(s, "&cVolume de 0 a 100.");
                    return true;
                }
            } else if (sous.equals("auto")) {
                y.set("auto", v.equalsIgnoreCase("on") || v.equalsIgnoreCase("oui") || v.equalsIgnoreCase("true"));
            } else {
                y.set("nom", v);
            }
            try {
                y.save(fichier);
                modifie = fichier.lastModified();
            } catch (Exception e) {
                SSNG.msg(s, "&cradio.yml non enregistre : " + e.getMessage());
                return true;
            }
            relancer();
            SSNG.msg(s, "&a" + nom() + " : " + sous + " = " + y.get(sous) + " &7(" + auditeurs.size() + " auditeur(s) relance(s))");
            return true;
        }
        if (sous.equals("info")) {
            SSNG.msg(s, "&d" + nom() + " &7: " + (url().isEmpty() ? "&cpas d'adresse" : "&f" + url()));
            SSNG.msg(s, "&7Volume " + conf().getInt("volume", 60) + " %, auto " + conf().getBoolean("auto") + ", " + auditeurs.size() + " auditeur(s).");
            return true;
        }
        if (!(s instanceof Player)) {
            SSNG.msg(s, "&c/radio url|volume|auto|nom|info");
            return true;
        }
        Player p = (Player) s;
        if (sous.equals("stop") || sous.equals("off") || (sous.isEmpty() && auditeurs.contains(p.getName()))) {
            eteindre(p, true);
        } else {
            allumer(p);
        }
        return true;
    }

    private boolean page(CommandSender s, String[] a) {
        if (!admin(s)) {
            SSNG.msg(s, "&cReserve aux admins.");
            return true;
        }
        if (a.length < 1) {
            SSNG.msg(s, "&c/page <adresse> [joueur] [-externe]");
            return true;
        }
        String u = a[0];
        if (!u.toLowerCase(Locale.ROOT).startsWith("http://") && !u.toLowerCase(Locale.ROOT).startsWith("https://")) {
            SSNG.msg(s, "&cL'adresse doit commencer par http:// ou https://");
            return true;
        }
        boolean externe = false;
        Player cible = s instanceof Player ? (Player) s : null;
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("-externe")) {
                externe = true;
            } else {
                cible = Bukkit.getPlayerExact(a[i]);
            }
        }
        if (cible == null) {
            SSNG.msg(s, "&cJoueur introuvable.");
            return true;
        }
        ouvrirPage(cible, u, !externe);
        SSNG.msg(s, "&aPage envoyee a " + cible.getName() + (externe ? " (navigateur externe)." : " (fenetre du jeu)."));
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

    // ------------------------------------------------------------------ evenements

    @EventHandler
    public void arrivee(PlayerJoinEvent e) {
        if (!conf().getBoolean("auto", false) || url().isEmpty()) {
            return;
        }
        final Player p = e.getPlayer();
        // laisser le client finir de se connecter avant d'envoyer le flux
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            public void run() {
                if (p.isOnline()) {
                    allumer(p);
                }
            }
        }, 100L);
    }

    @EventHandler
    public void depart(PlayerQuitEvent e) {
        auditeurs.remove(e.getPlayer().getName());
    }

    public void arreter() {
        for (String n : auditeurs) {
            Player p = Bukkit.getPlayerExact(n);
            if (p != null) {
                jouer(p, "", 0);
            }
        }
        auditeurs.clear();
    }

    /** Valeur d'un reglage de radio.yml (url, volume, auto, nom). */
    public Object valeur(String cle) {
        return conf().get(cle);
    }

    public List<String> sousCommandes() {
        List<String> l = new ArrayList<String>();
        l.add("stop");
        l.add("info");
        l.add("url");
        l.add("volume");
        l.add("auto");
        l.add("nom");
        return l;
    }
}
