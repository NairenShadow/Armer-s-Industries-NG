package fr.armersindustries.ssng.carte;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import fr.armersindustries.ssng.core.SSNG;
import fr.armersindustries.ssng.core.ReseauNG;

/**
 * Ecrans "Pays" natifs de NationsGUI (ceux des serveurs NG) alimentes avec les zones /f du serveur.
 * Le client connait deja les fenetres : le serveur envoie RemoteOpenFactionMainPacket, puis repond aux demandes
 * (FactionMainDataPacket, FactionSettingsDataPacket, FactionMembersDataPacket...) dans le format attendu.
 * Formats releves dans le client (voir claude/SPEC_PAYS dans le projet). Les cles marquees "obligatoire"
 * font planter le client si elles manquent : ne pas les retirer.
 *
 * Donnees propres aux pays (en plus de la zone : chunks, regles, spawn) : plugins/SSNG-Carte/pays.yml.
 */
public class InterfacePays implements ReseauNG.Recepteur {

    static final String CHEF = "LEADER";
    static final String OFFICIER = "OFFICER";
    static final String MEMBRE = "MEMBER";
    static final String RECRUE = "RECRUIT";
    private static final String[] TAGS = {"pvp", "build", "trade", "farm", "enterprises", "conquest", "pacifist", "aggresive"};
    private static final int LOGS_MAX = 60;
    /** Colonnes de l'ecran des permissions : 70 chef, 60 officier, 50 membre, 45 recrue, 35 allie, 20 neutre, 10 ennemi. */
    private static final String[][] PERMISSIONS = {
        {"build", "Construire et casser sur le territoire", "70,60,50"},
        {"chest_access", "Ouvrir les coffres du territoire", "70,60,50"},
        {"access", "Utiliser portes, leviers et boutons", "70,60,50,45"},
        {"sethome", "Deplacer le point d'arrivee du pays", "70,60"},
        {"setwarp", "Poser des points de teleportation", "70,60"},
        {"locations", "Gerer les lieux du pays", "70,60"},
        {"territory", "Gerer le territoire (claims)", "70,60"},
        {"kick", "Exclure des membres", "70,60"},
        {"settings", "Modifier les parametres du pays", "70"},
        {"perms", "Modifier les permissions", "70"},
        {"taxes", "Gerer les taxes", "70"},
        {"actions", "Actions du pays", "70,60"},
        {"diplomacy", "Diplomatie (allies, ennemis)", "70,60"},
        {"wars", "Gerer les guerres", "70,60"},
        {"assault", "Lancer un assaut", "70,60"},
        {"participate_assault", "Participer aux assauts", "70,60,50,45"},
        {"warzone", "Aller en warzone", "70,60,50,45"},
        {"schematic_save", "Enregistrer des schematics du territoire", "70,60,50"}};

    private final Carte plugin;
    private final ReseauNG reseau;
    private final File fichier;
    private final YamlConfiguration donnees;
    private final Gson gson = new Gson();

    public InterfacePays(Carte plugin, ReseauNG reseau) {
        this.plugin = plugin;
        this.reseau = reseau;
        this.fichier = new File(plugin.getDataFolder(), "pays.yml");
        this.donnees = YamlConfiguration.loadConfiguration(fichier);
        String[] paquets = {"FactionMainDataPacket", "FactionSettingsDataPacket", "FactionSaveSettingsDataPacket",
            "FactionSaveFlagDataPacket", "FactionGetImagePacket", "FactionWarDataPacket", "FactionMembersDataPacket",
            "FactionNewMembersDataPacket", "FactionPlayerDataPacket", "FactionProfilActionPacket", "FactionMainTPPacket",
            "FactionMainJoinPacket", "FactionLeavePacket", "FactionRemoveDiscordPacket", "FactionDisbandPacket",
            "FactionListDataPacket", "FactionListDetailsPacket"};
        for (String n : paquets) {
            reseau.ajouter(n, this);
        }
    }

    // ------------------------------------------------------------------ acces

    private Zones zones() {
        return plugin.zones();
    }

    static boolean admin(Player p) {
        return SSNG.admin(p);
    }

    private ConfigurationSection pays(Zone z) {
        ConfigurationSection s = donnees.getConfigurationSection("pays." + z.id);
        if (s == null) {
            s = donnees.createSection("pays." + z.id);
            s.set("creation", Long.valueOf(System.currentTimeMillis()));
            s.set("description", "");
            s.set("motd", "");
            s.set("entree", "");
            s.set("discord", "");
            s.set("ouvert", Boolean.FALSE);
            s.set("prive", Boolean.FALSE);
        }
        return s;
    }

    private void sauver() {
        try {
            donnees.save(fichier);
        } catch (Exception e) {
            plugin.getLogger().warning("pays.yml non enregistre : " + e.getMessage());
        }
    }

    /** Zone d'apres le nom affiche (ou l'identifiant) renvoye par le client. */
    Zone trouver(String nom) {
        if (nom == null) {
            return null;
        }
        Zone z = zones().zone(nom);
        if (z != null) {
            return z;
        }
        for (Zone x : zones().toutes()) {
            if (x.nom != null && x.nom.equalsIgnoreCase(nom.trim())) {
                return x;
            }
        }
        return null;
    }

    Map<String, String> membres(Zone z) {
        Map<String, String> r = new LinkedHashMap<String, String>();
        ConfigurationSection m = pays(z).getConfigurationSection("membres");
        if (m != null) {
            for (String k : m.getKeys(false)) {
                r.put(k, m.getString(k, MEMBRE));
            }
        }
        return r;
    }

    String rangDe(Zone z, String joueur) {
        for (Map.Entry<String, String> e : membres(z).entrySet()) {
            if (e.getKey().equalsIgnoreCase(joueur)) {
                return e.getValue();
            }
        }
        return null;
    }

    void mettreRang(Zone z, String joueur, String rang) {
        ConfigurationSection s = pays(z);
        for (String k : membres(z).keySet()) {
            if (k.equalsIgnoreCase(joueur)) {
                s.set("membres." + k, null);
            }
        }
        if (rang != null) {
            s.set("membres." + joueur, rang);
        }
        sauver();
    }

    /** Pays (zone) dont le joueur est membre, ou null. */
    Zone paysDe(String joueur) {
        for (Zone z : zones().toutes()) {
            if (rangDe(z, joueur) != null) {
                return z;
            }
        }
        return null;
    }

    private boolean peutGerer(Player p, Zone z) {
        return autorise(z, p, "settings");
    }

    private static String idRang(String rang) {
        if (CHEF.equals(rang)) {
            return "70";
        }
        if (OFFICIER.equals(rang)) {
            return "60";
        }
        if (MEMBRE.equals(rang)) {
            return "50";
        }
        if (RECRUE.equals(rang)) {
            return "45";
        }
        return "20"; // pas membre : neutre
    }

    private List<String> rangsAutorises(Zone z, String perm) {
        List<String> r = pays(z).getStringList("perms." + perm);
        if (!r.isEmpty() || pays(z).isList("perms." + perm)) {
            return r;
        }
        return defauts(perm);
    }

    /** Le joueur a-t-il cette permission du pays (selon son rang, ou neutre s'il n'est pas membre) ? Admins : toujours. */
    public boolean autorise(Zone z, Player p, String perm) {
        if (droit(p, "gerer-tous")) {
            return true;
        }
        String rang = rangDe(z, p.getName());
        if (CHEF.equals(rang)) {
            return true;
        }
        if (masquee(perm)) {
            return false;
        }
        return rangsAutorises(z, perm).contains(idRang(rang));
    }

    // ------------------------------------------------------------------ reglages globaux (/reglages)

    /** Actions reglables par grade : id, libelle, grade par defaut (joueur, modo, op). */
    public static final String[][] DROITS = {
        {"voir-prives", "Voir et ouvrir les pays prives", "op"},
        {"gerer-tous", "Gerer n'importe quel pays (parametres, membres, TP)", "op"},
        {"rejoindre-libre", "Rejoindre un pays sans invitation", "op"}};

    public static String[][] permissions() {
        return PERMISSIONS;
    }

    public String niveauDroit(String action) {
        for (String[] d : DROITS) {
            if (d[0].equals(action)) {
                return donnees.getString("reglages.droits." + action, d[2]);
            }
        }
        return "op";
    }

    public void reglerDroit(String action, String niveau) {
        donnees.set("reglages.droits." + action, niveau);
        sauver();
    }

    /** Le joueur a-t-il ce droit (grade minimum regle dans /reglages) ? */
    public boolean droit(Player p, String action) {
        if (admin(p)) {
            return true;
        }
        String n = niveauDroit(action);
        if (n.equals("joueur")) {
            return true;
        }
        if (n.equals("modo")) {
            return SSNG.staff(p);
        }
        return false;
    }

    public boolean masquee(String perm) {
        return donnees.getStringList("reglages.masquees").contains(perm);
    }

    public void basculerMasquee(String perm) {
        List<String> l = new ArrayList<String>(donnees.getStringList("reglages.masquees"));
        if (!l.remove(perm)) {
            l.add(perm);
        }
        donnees.set("reglages.masquees", l);
        sauver();
    }

    /** Rangs coches par defaut pour une permission (pays qui ne l'ont pas encore reglee). */
    public List<String> defauts(String perm) {
        if (donnees.isList("reglages.defauts." + perm)) {
            return donnees.getStringList("reglages.defauts." + perm);
        }
        for (String[] pr : PERMISSIONS) {
            if (pr[0].equals(perm)) {
                return java.util.Arrays.asList(pr[2].split(","));
            }
        }
        return java.util.Arrays.asList("70");
    }

    public void basculerDefaut(String perm, String id) {
        List<String> l = new ArrayList<String>(defauts(perm));
        if (!l.remove(id)) {
            l.add(id);
        }
        donnees.set("reglages.defauts." + perm, l);
        sauver();
    }

    public boolean estPrivePublic(Zone z) {
        return estPrive(z);
    }

    public boolean estOuvert(Zone z) {
        return pays(z).getBoolean("ouvert", false);
    }

    public int nbMembres(Zone z) {
        return membres(z).size();
    }

    public String chefDe(Zone z) {
        return chef(z);
    }

    /** La zone est-elle un pays (au moins un membre) ? */
    public boolean estPays(Zone z) {
        return !membres(z).isEmpty();
    }

    private boolean estPrive(Zone z) {
        return pays(z).getBoolean("prive", false);
    }

    private void journal(Zone z, String joueur, String action, String cible) {
        ConfigurationSection s = pays(z);
        List<String> l = new ArrayList<String>(s.getStringList("logs"));
        l.add(0, joueur + "##" + action + (cible == null ? "" : "##" + cible) + "##" + System.currentTimeMillis());
        while (l.size() > LOGS_MAX) {
            l.remove(l.size() - 1);
        }
        s.set("logs", l);
        sauver();
    }

    // ------------------------------------------------------------------ ouverture

    /** Ouvre la page d'un pays chez le joueur. Retourne un message d'erreur, ou null si c'est envoye. */
    public String ouvrir(Player p, Zone z) {
        if (!reseau.pret()) {
            return "L'interface NationsGUI n'est pas branchee sur ce serveur.";
        }
        if (estPrive(z) && !droit(p, "voir-prives") && rangDe(z, p.getName()) == null) {
            return "Ce pays est prive.";
        }
        final String nom = z.nom == null ? z.id : z.nom;
        reseau.envoyer(p, "RemoteOpenFactionMainPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(nom);
            }
        });
        return null;
    }

    /** Ouvre la liste des pays (ecran Zephyr de NG). */
    public String ouvrirListe(Player p) {
        if (!reseau.pret()) {
            return "L'interface NationsGUI n'est pas branchee sur ce serveur.";
        }
        reseau.envoyer(p, "RemoteOpenFactionListPacket", null);
        return null;
    }

    private boolean visible(Player p, Zone z) {
        return !estPrive(z) || droit(p, "voir-prives") || rangDe(z, p.getName()) != null;
    }

    /** Une ligne de la liste (toutes les valeurs en chaines, nombres entiers). */
    private JsonObject ligne(Player p, Zone z, int position) {
        ConfigurationSection s = pays(z);
        Map<String, String> m = membres(z);
        int enLigne = 0;
        for (String n : m.keySet()) {
            if (Bukkit.getPlayerExact(n) != null) {
                enLigne++;
            }
        }
        JsonObject o = new JsonObject();
        o.addProperty("name", z.nom == null ? z.id : z.nom);
        o.addProperty("position", String.valueOf(position));
        o.addProperty("level", String.valueOf(Math.max(1, s.getInt("niveau", 1))));
        o.addProperty("players", enLigne + "/" + m.size());
        o.addProperty("isReferent", "false");
        o.addProperty("isInPillage", "false");
        o.addProperty("hasUnesco", "false");
        o.addProperty("forSale", "false");
        // cles de l'ancienne liste NG (au cas ou le client l'ouvre) : lues sans test
        o.addProperty("price", "-1");
        o.addProperty("recruitment", String.valueOf(s.getBoolean("ouvert", false)));
        o.addProperty("recruter_online", "false");
        o.addProperty("nb_actions", "0");
        o.addProperty("relation_my_country", "neutral");
        return o;
    }

    private void envoyerListe(Player p) {
        List<Zone> l = new ArrayList<Zone>();
        for (Zone z : zones().toutes()) {
            if (visible(p, z)) {
                l.add(z);
            }
        }
        // classement : nombre de membres, puis nombre de chunks
        final Map<Zone, Integer> poids = new HashMap<Zone, Integer>();
        for (Zone z : l) {
            poids.put(z, Integer.valueOf(membres(z).size() * 10000 + zones().nbChunks(z)));
        }
        java.util.Collections.sort(l, new java.util.Comparator<Zone>() {
            public int compare(Zone a, Zone b) {
                return poids.get(b).intValue() - poids.get(a).intValue();
            }
        });
        JsonArray a = new JsonArray();
        JsonObject mien = new JsonObject();
        Zone sien = paysDe(p.getName());
        for (int i = 0; i < l.size(); i++) {
            JsonObject o = ligne(p, l.get(i), i + 1);
            a.add(o);
            if (l.get(i) == sien) {
                mien = o;
            }
        }
        final String liste = a.toString();
        final String moi = mien.toString();
        reseau.envoyer(p, "FactionListDataPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(liste);
                out.writeUTF(moi);
            }
        });
    }

    private void envoyerDetails(Player p, final String nom) {
        Zone z = trouver(nom);
        JsonObject o = new JsonObject();
        if (z != null && visible(p, z)) {
            ConfigurationSection s = pays(z);
            long jours = (System.currentTimeMillis() - s.getLong("creation", System.currentTimeMillis())) / 86400000L;
            o.addProperty("description", sansCouleurs(s.getString("description", "")));
            o.addProperty("leader", chef(z));
            o.addProperty("leader_online", String.valueOf(!chef(z).isEmpty() && Bukkit.getPlayerExact(chef(z)) != null));
            o.addProperty("age", String.valueOf(Math.max(0, jours)));
            o.addProperty("allianceName", "");
            o.addProperty("relation", "neutral");
            o.addProperty("isRecruiting", String.valueOf(s.getBoolean("ouvert", false)));
            o.addProperty("isInPillage", "false");
            o.addProperty("isReferent", "false");
            o.addProperty("hasUnesco", "false");
            String banniere = s.getString("banniere", "");
            if (!banniere.isEmpty()) {
                o.addProperty("banner", banniere);
            }
        }
        final String json = o.toString();
        reseau.envoyer(p, "FactionListDetailsPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(nom);
                out.writeUTF(json);
            }
        });
    }

    public void regler(Zone z, String cle, Object valeur) {
        pays(z).set(cle, valeur);
        sauver();
    }

    public Object valeur(Zone z, String cle) {
        return pays(z).get(cle);
    }

    // ------------------------------------------------------------------ reception

    public void recu(Player p, String paquet, DataInputStream in) throws Exception {
        if (paquet.equals("FactionMainDataPacket")) {
            Zone z = trouver(in.readUTF());
            if (z != null && visible(p, z)) {
                envoyerUtf(p, "FactionMainDataPacket", principal(p, z).toString(), Boolean.FALSE);
            }
        } else if (paquet.equals("FactionSettingsDataPacket")) {
            Zone z = trouver(in.readUTF());
            if (z != null && peutGerer(p, z)) {
                envoyerUtf(p, "FactionSettingsDataPacket", parametres(z).toString(), null);
            }
        } else if (paquet.equals("FactionSaveSettingsDataPacket")) {
            sauverParametres(p, in);
        } else if (paquet.equals("FactionSaveFlagDataPacket")) {
            sauverDrapeau(p, in.readUTF());
        } else if (paquet.equals("FactionGetImagePacket")) {
            String nom = in.readUTF();
            Zone z = trouver(nom);
            final String img = z == null ? "" : pays(z).getString("drapeau", "");
            final String n = nom;
            reseau.envoyer(p, "FactionGetImagePacket", new ReseauNG.Ecrivain() {
                public void ecrire(DataOutputStream out) throws Exception {
                    out.writeUTF(n);
                    out.writeUTF(img);
                }
            });
        } else if (paquet.equals("FactionWarDataPacket")) {
            in.readUTF();
            envoyerUtf(p, "FactionWarDataPacket", "[]", null);
        } else if (paquet.equals("FactionMembersDataPacket")) {
            Zone z = trouver(in.readUTF());
            if (z != null) {
                envoyerUtf(p, "FactionMembersDataPacket", listeMembres(z).toString(), null);
            }
        } else if (paquet.equals("FactionNewMembersDataPacket")) {
            in.readUTF();
            reseau.envoyer(p, "FactionNewMembersDataPacket", new ReseauNG.Ecrivain() {
                public void ecrire(DataOutputStream out) throws Exception {
                    out.writeUTF("{}");
                    out.writeInt(0);
                }
            });
        } else if (paquet.equals("FactionPlayerDataPacket")) {
            envoyerUtf(p, "FactionPlayerDataPacket", infobulle(in.readUTF()).toString(), null);
        } else if (paquet.equals("FactionProfilActionPacket")) {
            String cible = in.readUTF();
            in.readUTF();
            actionMembre(p, cible, in.readUTF());
        } else if (paquet.equals("FactionMainTPPacket")) {
            Zone z = trouver(in.readUTF());
            if (z != null && z.spawn() != null && (droit(p, "gerer-tous") || rangDe(z, p.getName()) != null)) {
                p.closeInventory();
                p.teleport(z.spawn());
            }
        } else if (paquet.equals("FactionMainJoinPacket")) {
            rejoindre(p, in.readUTF());
        } else if (paquet.equals("FactionLeavePacket")) {
            quitter(p);
        } else if (paquet.equals("FactionRemoveDiscordPacket")) {
            Zone z = trouver(in.readUTF());
            if (z != null && peutGerer(p, z)) {
                regler(z, "discord", "");
            }
        } else if (paquet.equals("FactionListDataPacket")) {
            envoyerListe(p);
        } else if (paquet.equals("FactionListDetailsPacket")) {
            envoyerDetails(p, in.readUTF());
        } else if (paquet.equals("FactionDisbandPacket")) {
            SSNG.msg(p, "&7Pour supprimer un pays : &f/f supprimer <zone> &7(admins).");
        }
    }

    private void envoyerUtf(Player p, String paquet, final String json, final Boolean apres) {
        if (json.length() > 60000) {
            plugin.getLogger().warning("[Pays] donnees trop longues pour " + paquet + " (" + json.length() + " caracteres)");
        }
        reseau.envoyer(p, paquet, new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(json);
                if (apres != null) {
                    out.writeBoolean(apres.booleanValue());
                }
            }
        });
    }

    // ------------------------------------------------------------------ page principale

    private static String sansCouleurs(String s) {
        return s == null ? "" : s.replaceAll("[&§][0-9a-fk-orA-FK-OR]", "");
    }

    private static String symbole(String rang) {
        if (CHEF.equals(rang)) {
            return "**";
        }
        if (OFFICIER.equals(rang)) {
            return "*";
        }
        if (RECRUE.equals(rang)) {
            return "-";
        }
        return "+";
    }

    private static JsonArray tableau(List<String> l) {
        JsonArray a = new JsonArray();
        for (String s : l) {
            a.add(new com.google.gson.JsonPrimitive(s));
        }
        return a;
    }

    private String chef(Zone z) {
        for (Map.Entry<String, String> e : membres(z).entrySet()) {
            if (CHEF.equals(e.getValue())) {
                return e.getKey();
            }
        }
        return "";
    }

    JsonObject principal(Player p, Zone z) {
        ConfigurationSection s = pays(z);
        Map<String, String> m = membres(z);
        List<String> enLigne = new ArrayList<String>();
        List<String> horsLigne = new ArrayList<String>();
        for (Map.Entry<String, String> e : m.entrySet()) {
            String ligne = "0#" + symbole(e.getValue()) + " " + e.getKey();
            if (Bukkit.getPlayerExact(e.getKey()) != null) {
                enLigne.add(ligne);
            } else {
                horsLigne.add(ligne);
            }
        }
        List<String> liste = new ArrayList<String>(enLigne);
        liste.addAll(horsLigne);
        List<String> nomsEnLigne = new ArrayList<String>();
        for (String l : enLigne) {
            nomsEnLigne.add(l.substring(l.indexOf(' ') + 1));
        }
        String rang = rangDe(z, p.getName());
        boolean gere = peutGerer(p, z);
        long jours = (System.currentTimeMillis() - s.getLong("creation", System.currentTimeMillis())) / 86400000L;
        int chunks = zones().nbChunks(z);

        JsonObject o = new JsonObject();
        o.addProperty("name", z.nom == null ? z.id : z.nom);
        o.addProperty("id", z.id);
        o.addProperty("leader", chef(z));
        o.addProperty("description", sansCouleurs(s.getString("description", "")));
        o.add("tags", tableau(s.getStringList("tags")));
        o.addProperty("level", String.valueOf(Math.max(1, s.getInt("niveau", 1))));
        o.addProperty("progress", Double.valueOf(s.getDouble("progression", 0)));
        o.addProperty("score", String.valueOf(s.getInt("score", 0)));
        o.addProperty("claims", String.valueOf(chunks));
        o.addProperty("mmr", String.valueOf(s.getInt("mmr", 0)));
        o.addProperty("power", String.valueOf(s.getInt("power", m.size())));
        o.addProperty("maxpower", String.valueOf(s.getInt("maxpower", Math.max(m.size(), chunks))));
        o.addProperty("powerboost_others", "");
        o.addProperty("age", String.valueOf(Math.max(0, jours)));
        o.add("players_online", tableau(nomsEnLigne));
        o.addProperty("count_players_offline", Double.valueOf(horsLigne.size()));
        o.add("players_main_list", tableau(liste));
        o.addProperty("actualRelation", "neutral");
        o.addProperty("isLeader", Boolean.valueOf(CHEF.equals(rang)));
        o.addProperty("isInCountry", Boolean.valueOf(rang != null));
        o.addProperty("isAdmin", Boolean.valueOf(droit(p, "gerer-tous")));
        o.addProperty("isOp", Boolean.valueOf(droit(p, "gerer-tous")));
        boolean adm = droit(p, "rejoindre-libre");
        o.addProperty("isOpen", Boolean.valueOf(adm || s.getBoolean("ouvert", false)));
        o.addProperty("playerHasFaction", Boolean.valueOf(!adm && paysDe(p.getName()) != null));
        o.addProperty("isLeaderInHisCountry", Boolean.FALSE);
        o.addProperty("isInvited", Boolean.FALSE);
        o.addProperty("isForSale", Boolean.FALSE);
        o.addProperty("canBeSale", Boolean.FALSE);
        o.addProperty("hasEmbargo", Boolean.FALSE);
        o.addProperty("hasHome", Boolean.valueOf(z.spawn() != null));
        o.addProperty("isReferent", Boolean.FALSE);
        o.addProperty("playerHasBankAcess", Boolean.FALSE);
        String discord = s.getString("discord", "");
        o.addProperty("discord", discord);
        o.addProperty("canRemoveDiscord", gere ? "true" : "false");
        String drapeau = s.getString("drapeau", "");
        if (!drapeau.isEmpty()) {
            o.addProperty("flagImage", drapeau);
        }
        List<Integer> pixels = s.getIntegerList("pixels");
        if (pixels.size() == 338) {
            JsonArray a = new JsonArray();
            for (Integer i : pixels) {
                a.add(new com.google.gson.JsonPrimitive(i));
            }
            o.add("flagPixels", a);
        }
        List<String> perms = new ArrayList<String>();
        if (gere) {
            perms.add("settings##true");
            perms.add("flag##true");
            perms.add("perms##true");
            perms.add("wars##true");
        }
        o.add("permissions", tableau(perms));
        o.add("researchesLevel", new JsonObject());
        return o;
    }

    // ------------------------------------------------------------------ parametres

    JsonObject parametres(Zone z) {
        ConfigurationSection s = pays(z);
        JsonObject o = new JsonObject();
        o.addProperty("description", s.getString("description", ""));
        o.addProperty("motd", s.getString("motd", ""));
        o.addProperty("entryMsg", s.getString("entree", ""));
        o.addProperty("discord", s.getString("discord", ""));
        JsonObject roles = new JsonObject();
        ConfigurationSection rn = s.getConfigurationSection("roles");
        if (rn != null) {
            for (String k : rn.getKeys(false)) {
                roles.addProperty(k, rn.getString(k));
            }
        }
        o.add("rolesName", roles);
        o.add("tags", tableau(s.getStringList("tags")));
        o.addProperty("open", Boolean.valueOf(s.getBoolean("ouvert", false)));
        // la case "Pays ouvert aux recrutements" sert a afficher le pays aux joueurs (decochee = pays prive)
        o.addProperty("recruitmentOpen", Boolean.valueOf(!s.getBoolean("prive", false)));
        o.addProperty("doKickRecruitWarReason", Boolean.FALSE);
        o.addProperty("doKickMemberNegativePower", Boolean.FALSE);
        JsonObject perms = new JsonObject();
        for (String[] pr : PERMISSIONS) {
            if (masquee(pr[0])) {
                continue;
            }
            JsonObject e = new JsonObject();
            e.addProperty("description", pr[1]);
            e.add("permissions", tableau(rangsAutorises(z, pr[0])));
            perms.add(pr[0], e);
        }
        o.add("perms", perms);
        o.add("logs", tableau(s.getStringList("logs")));
        return o;
    }

    private void sauverParametres(Player p, DataInputStream in) throws Exception {
        String nom = in.readUTF();
        String description = in.readUTF();
        String motd = in.readUTF();
        String entree = in.readUTF();
        String discord = in.readUTF();
        String tags = in.readUTF();
        boolean ouvert = in.readBoolean();
        boolean recrutement = in.readBoolean();
        String roles = in.readUTF();
        String perms = in.readUTF();
        in.readBoolean();
        in.readBoolean();
        Zone z = trouver(nom);
        if (z == null || !peutGerer(p, z)) {
            return;
        }
        ConfigurationSection s = pays(z);
        s.set("description", limite(description, 500));
        s.set("motd", limite(motd, 200));
        s.set("entree", limite(entree, 200));
        s.set("discord", discord.startsWith("https://discord") || discord.isEmpty() ? discord : s.getString("discord", ""));
        s.set("ouvert", Boolean.valueOf(ouvert));
        s.set("prive", Boolean.valueOf(!recrutement));
        try {
            List<String> t = new ArrayList<String>();
            for (JsonElement e : new JsonParser().parse(tags).getAsJsonArray()) {
                String v = e.getAsString();
                if (java.util.Arrays.asList(TAGS).contains(v)) {
                    t.add(v);
                }
            }
            s.set("tags", t);
            JsonObject r = new JsonParser().parse(roles).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : r.entrySet()) {
                s.set("roles." + e.getKey(), limite(e.getValue().getAsString(), 24));
            }
            JsonObject pr = new JsonParser().parse(perms).getAsJsonObject();
            if (!autorise(z, p, "perms")) {
                pr = new JsonObject();
            }
            for (Map.Entry<String, JsonElement> e : pr.entrySet()) {
                List<String> ids = new ArrayList<String>();
                for (JsonElement x : e.getValue().getAsJsonArray()) {
                    ids.add(x.getAsString());
                }
                s.set("perms." + e.getKey(), ids);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("[Pays] parametres partiellement illisibles pour " + z.id + " : " + e);
        }
        sauver();
        journal(z, p.getName(), "edit_perms", null);
        SSNG.msg(p, "&aParametres de " + z.nom + " enregistres.");
    }

    private static String limite(String s, int n) {
        return s == null ? "" : s.length() > n ? s.substring(0, n) : s;
    }

    private void sauverDrapeau(Player p, String json) {
        try {
            JsonObject o = new JsonParser().parse(json).getAsJsonObject();
            final String nom = o.get("factionName").getAsString();
            Zone z = trouver(nom);
            if (z == null || !peutGerer(p, z)) {
                return;
            }
            String img = o.has("imageCode") ? o.get("imageCode").getAsString() : "";
            if (img.length() > 40000) {
                SSNG.msg(p, "&cDrapeau trop lourd.");
                return;
            }
            List<Integer> pixels = new ArrayList<Integer>();
            if (o.has("imagePixels")) {
                for (JsonElement e : o.get("imagePixels").getAsJsonArray()) {
                    pixels.add(Integer.valueOf(e.getAsInt()));
                }
            }
            ConfigurationSection s = pays(z);
            s.set("drapeau", img);
            s.set("pixels", pixels.size() == 338 ? pixels : null);
            sauver();
            journal(z, p.getName(), "edit_flag", null);
            // accuse de reception : le client vide son cache et redemande la page
            JsonObject r = new JsonObject();
            r.addProperty("factionName", nom);
            envoyerUtf(p, "FactionSaveFlagDataPacket", r.toString(), null);
        } catch (Exception e) {
            plugin.getLogger().warning("[Pays] drapeau illisible : " + e);
        }
    }

    // ------------------------------------------------------------------ membres

    JsonObject listeMembres(Zone z) {
        JsonObject o = new JsonObject();
        ConfigurationSection s = pays(z);
        for (Map.Entry<String, String> e : membres(z).entrySet()) {
            JsonObject m = new JsonObject();
            m.addProperty("rank", e.getValue());
            m.addProperty("isOnline", Boolean.valueOf(Bukkit.getPlayerExact(e.getKey()) != null));
            m.addProperty("title", s.getString("titres." + e.getKey(), ""));
            m.addProperty("bankMember", Boolean.FALSE);
            // l'ecran Membres decoupe la cle sur un espace et garde la 2e partie : "0 Pseudo"
            o.add("0 " + e.getKey(), m);
        }
        return o;
    }

    JsonObject infobulle(String joueur) {
        JsonObject o = new JsonObject();
        o.addProperty("name", joueur);
        Zone z = paysDe(joueur);
        o.addProperty("title", z == null ? "" : pays(z).getString("titres." + joueur, ""));
        Player en = Bukkit.getPlayerExact(joueur);
        if (en != null) {
            o.addProperty("offline_days", "online");
        } else {
            org.bukkit.OfflinePlayer op = Bukkit.getOfflinePlayer(joueur);
            long dernier = op == null ? 0 : op.getLastPlayed();
            o.addProperty("offline_days", String.valueOf(dernier <= 0 ? 0 : (System.currentTimeMillis() - dernier) / 86400000L));
        }
        return o;
    }

    private void actionMembre(Player p, String cible, String action) {
        Zone z = paysDe(cible);
        if (z == null) {
            return;
        }
        boolean gere = peutGerer(p, z);
        String rang = rangDe(z, cible);
        if (action.equals("exclude")) {
            if (!autorise(z, p, "kick") || CHEF.equals(rang) || cible.equalsIgnoreCase(p.getName())) {
                SSNG.msg(p, "&cTu ne peux pas exclure ce joueur.");
                return;
            }
            mettreRang(z, cible, null);
            journal(z, p.getName(), "exclude", cible);
        } else if (!gere) {
            SSNG.msg(p, "&cSeul le chef (ou un admin) peut changer les rangs.");
            return;
        } else if (action.equals("promote_member") || action.equals("demote_member")) {
            mettreRang(z, cible, MEMBRE);
            journal(z, p.getName(), action, cible);
        } else if (action.equals("promote_officer")) {
            mettreRang(z, cible, OFFICIER);
            journal(z, p.getName(), action, cible);
        } else if (action.equals("demote_recruit")) {
            mettreRang(z, cible, RECRUE);
            journal(z, p.getName(), action, cible);
        } else if (action.equals("promote_leader")) {
            String ancien = chef(z);
            if (!ancien.isEmpty()) {
                mettreRang(z, ancien, OFFICIER);
            }
            mettreRang(z, cible, CHEF);
            journal(z, p.getName(), action, cible);
        } else {
            return;
        }
        SSNG.msg(p, "&a" + cible + " : " + action.replace('_', ' ') + " (" + z.nom + ").");
        envoyerUtf(p, "FactionMembersDataPacket", listeMembres(z).toString(), null);
    }

    private void rejoindre(Player p, final String nom) {
        Zone z = trouver(nom);
        if (z == null) {
            return;
        }
        Zone ancien = paysDe(p.getName());
        if (ancien == z) {
            return;
        }
        if (ancien != null && !droit(p, "rejoindre-libre")) {
            SSNG.msg(p, "&cTu es deja dans un pays : quitte-le d'abord.");
            return;
        }
        if (!pays(z).getBoolean("ouvert", false) && !droit(p, "rejoindre-libre")) {
            SSNG.msg(p, "&cCe pays n'est pas ouvert : demande a son chef.");
            return;
        }
        if (ancien != null) {
            // un admin change de pays : il quitte l'ancien
            mettreRang(ancien, p.getName(), null);
            journal(ancien, p.getName(), "leave", null);
        }
        mettreRang(z, p.getName(), chef(z).isEmpty() ? CHEF : droit(p, "rejoindre-libre") ? OFFICIER : RECRUE);
        journal(z, p.getName(), "join", null);
        SSNG.msg(p, "&aTu as rejoint " + z.nom + ".");
        // accuse de reception : le client redemande la page et l'affiche a jour
        reseau.envoyer(p, "FactionMainJoinPacket", new ReseauNG.Ecrivain() {
            public void ecrire(DataOutputStream out) throws Exception {
                out.writeUTF(nom);
            }
        });
    }

    private void quitter(Player p) {
        Zone z = paysDe(p.getName());
        if (z == null) {
            return;
        }
        if (CHEF.equals(rangDe(z, p.getName())) && membres(z).size() > 1) {
            SSNG.msg(p, "&cPasse d'abord la direction a un autre membre (onglet Membres).");
            return;
        }
        mettreRang(z, p.getName(), null);
        journal(z, p.getName(), "leave", null);
        SSNG.msg(p, "&7Tu as quitte " + z.nom + ".");
        p.closeInventory();
    }

    /** Texte d'aide pour /f pays. */
    static List<String> aide() {
        List<String> l = new ArrayList<String>();
        l.add("&6/f f [pays] &7: ouvre l'interface du pays (le tien, celui ou tu es, ou celui nomme)");
        l.add("&6/f pays <zone> chef <joueur> &7: nomme le chef");
        l.add("&6/f pays <zone> ajouter|retirer <joueur> &7: membres");
        l.add("&6/f pays <zone> prive on|off &7: prive = seuls les admins et les membres l'ouvrent");
        l.add("&6/f pays <zone> ouvert on|off &7: tout le monde peut rejoindre");
        l.add("&6/f pays <zone> banniere <adresse image> &7: image du panneau dans la liste des pays");
        return l;
    }

    /** /f pays <zone> <reglage> ... (admins). */
    void commandeAdmin(Player p, String[] a) {
        if (a.length < 3) {
            for (String l : aide()) {
                SSNG.msg(p, l);
            }
            return;
        }
        Zone z = trouver(a[1]);
        if (z == null) {
            SSNG.msg(p, "&cZone introuvable : " + a[1]);
            return;
        }
        String r = a[2].toLowerCase(Locale.ROOT);
        String v = a.length > 3 ? a[3] : "";
        if (r.equals("chef") && !v.isEmpty()) {
            String ancien = chef(z);
            if (!ancien.isEmpty() && !ancien.equalsIgnoreCase(v)) {
                mettreRang(z, ancien, OFFICIER);
            }
            mettreRang(z, v, CHEF);
            journal(z, p.getName(), "promote_leader", v);
        } else if (r.equals("ajouter") && !v.isEmpty()) {
            Zone autre = paysDe(v);
            if (autre != null && autre != z) {
                SSNG.msg(p, "&c" + v + " est deja dans " + autre.nom + ".");
                return;
            }
            mettreRang(z, v, rangDe(z, v) == null ? MEMBRE : rangDe(z, v));
            journal(z, p.getName(), "invite_start", v);
        } else if (r.equals("retirer") && !v.isEmpty()) {
            mettreRang(z, v, null);
            journal(z, p.getName(), "exclude", v);
        } else if (r.equals("banniere")) {
            if (!v.isEmpty() && !v.startsWith("https://") && !v.startsWith("http://")) {
                SSNG.msg(p, "&cAdresse d'image http(s) attendue.");
                return;
            }
            regler(z, "banniere", v);
        } else if (r.equals("prive") || r.equals("ouvert")) {
            boolean oui = v.equalsIgnoreCase("on") || v.equalsIgnoreCase("oui") || v.equalsIgnoreCase("true");
            regler(z, r, Boolean.valueOf(oui));
        } else {
            for (String l : aide()) {
                SSNG.msg(p, l);
            }
            return;
        }
        SSNG.msg(p, "&aPays " + z.nom + " : " + r + (v.isEmpty() ? "" : " " + v) + " ok.");
    }

    /** Pour le choix du pays a ouvrir par /f f sans argument. */
    Zone paysPourOuvrir(Player p) {
        Zone z = paysDe(p.getName());
        if (z != null) {
            return z;
        }
        Location l = p.getLocation();
        return zones().zoneA(l);
    }

    @SuppressWarnings("unused")
    private Map<String, Object> vide() {
        return new HashMap<String, Object>();
    }
}
