/**
 * Serveur gratuit 100 % autonome sur Cloudflare Workers (offre gratuite : 100 000 requêtes/jour).
 * Aucun GitHub ni Firebase requis.
 *
 * Configuration sur Cloudflare Workers (une seule fois) :
 * 1. Crée un KV Namespace nommé "SAM_ANNONCE_KV" et lie-le à ce Worker sous le nom de variable : SAM_ANNONCE_KV
 * 2. Ajoute une variable secrète (Secret) nommée : ADMIN_SECRET (mot de passe de ton choix)
 * 3. Déploie ce fichier et copie l'URL du Worker (ex: https://sam-annonce.ton-nom.workers.dev)
 */
export default {
  async fetch(request, env) {
    const corsHeaders = {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type, Authorization",
    };

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders });
    }

    const KV_KEY = "current_announcement";

    // Lecture publique pour tous les utilisateurs de Sam AI (GET)
    if (request.method === "GET") {
      const raw = await env.SAM_ANNONCE_KV.get(KV_KEY);
      const body =
        raw ||
        JSON.stringify({
          actif: false,
          id: 0,
          titre: "Information Sam AI",
          message: "",
          texte_bouton: "Compris",
          lien: "",
        });

      return new Response(body, {
        status: 200,
        headers: {
          ...corsHeaders,
          "Content-Type": "application/json; charset=utf-8",
          "Cache-Control": "no-store, no-cache, must-revalidate",
        },
      });
    }

    // Publication réservée à la page Admin Sam AI (POST / PUT)
    if (request.method === "POST" || request.method === "PUT") {
      const authHeader = request.headers.get("Authorization") || "";
      const expected = env.ADMIN_SECRET ? `Bearer ${env.ADMIN_SECRET}` : "";

      if (!expected || authHeader !== expected) {
        return new Response(
          JSON.stringify({ error: "Accès refusé : mot de passe serveur invalide." }),
          {
            status: 401,
            headers: { ...corsHeaders, "Content-Type": "application/json; charset=utf-8" },
          }
        );
      }

      try {
        const input = await request.json();
        const payload = {
          actif: Boolean(input.actif),
          id: Number.parseInt(String(input.id || 0), 10) || 1,
          titre: String(input.titre || "Information Sam AI").trim().slice(0, 80),
          message: String(input.message || "").trim().slice(0, 600),
          texte_bouton: String(input.texte_bouton || "Compris").trim().slice(0, 40) || "Compris",
          lien: String(input.lien || "").trim(),
        };

        if (!payload.message) {
          return new Response(
            JSON.stringify({ error: "Le message ne peut pas être vide." }),
            {
              status: 400,
              headers: { ...corsHeaders, "Content-Type": "application/json; charset=utf-8" },
            }
          );
        }

        await env.SAM_ANNONCE_KV.put(KV_KEY, JSON.stringify(payload, null, 2));

        return new Response(JSON.stringify({ ok: true, announcement: payload }), {
          status: 200,
          headers: { ...corsHeaders, "Content-Type": "application/json; charset=utf-8" },
        });
      } catch (err) {
        return new Response(
          JSON.stringify({ error: "Format JSON invalide." }),
          {
            status: 400,
            headers: { ...corsHeaders, "Content-Type": "application/json; charset=utf-8" },
          }
        );
      }
    }

    return new Response("Method Not Allowed", { status: 405, headers: corsHeaders });
  },
};
