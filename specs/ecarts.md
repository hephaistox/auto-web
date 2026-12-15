# auto-web — Écarts

Écarts relevés entre le code de `main` (b0cf9c9, 2026-12-15) et les exigences de `auto_web.sysreq` ou du socle
(`landing/socle/socle_web.sysreq`), lors de la rétro-spécification (issue #10). Chaque écart marqué « vérifié » a été
reproduit en exécutant le code ; les autres viennent de la lecture.

À trancher à la relecture (issue #12) : corriger le code, ou changer l'exigence. La correction se fait à l'étape 4
(issue #13).

## Anomalies

| Id | Constat | Source | Exigence concernée |
|----|---------|--------|--------------------|
| E-01 | **Vérifié.** `clabelled-img` passe ses arguments à `cimg` dans le désordre (`opts img width-kw` au lieu de `opts width-kw img`) : l'image affichée est l'image « non définie », et la map de l'image se retrouve dans les largeurs du style. | `auto_web_cljc/src/auto_web/components/img.cljc:clabelled-img` | REQ-CMP-014 |
| E-02 | **Vérifié.** `cbadge` n'existe qu'à 5 arguments : sans map d'options, l'appel à 4 arguments lève `ArityException`. La branche « sans options » décale en plus les arguments et perd le texte. | `auto_web_cljc/src/auto_web/components/badge.cljc:cbadge` | REQ-CMP-002, REQ-CMP-006 |
| E-03 | **Vérifié.** `cbutton` et `clink-button` exigent 3 arguments même sans options ; sans map, les arguments sont décalés et le texte est perdu. Les deux fonctions sont identiques (doublon). | `auto_web_cljc/src/auto_web/components/button.cljc` | REQ-CMP-002, REQ-CMP-005 |
| E-04 | **Vérifié.** `cselector` sans `selected` lève `NullPointerException` : la valeur par défaut 1 annoncée par la docstring n'est pas appliquée. `selected` est borné entre 0 et `n`, alors que les numéros commencent à 1 : 0 est accepté. | `auto_web_cljc/src/auto_web/components/selector.cljc:cselector` | REQ-CMP-020, REQ-CMP-021 |
| E-05 | **Vérifié.** La carte de personne cherche sa fenêtre par `getElementById(":nom")` (le mot-clé avec son deux-points) alors que l'élément a l'identifiant `nom` : la fenêtre ne s'ouvre ni ne se ferme. Côté serveur, le gestionnaire est écrit dans un attribut `on-click`, que le navigateur ignore (l'attribut HTML est `onclick`). | `auto_web_cljc/src/auto_web/assembled/people_card.cljc:on-open-modal, on-close-modal, cpeople-card*` | REQ-CMP-023 |
| E-06 | **Vérifié.** `js-lang` met la langue dans un `<script>` en ligne ; rendu par hiccup2, son contenu est échappé (`window.varlang = &apos;fr&apos;;`) : le script est invalide et le navigateur ne reçoit jamais la langue. | `auto_web_cljc/src/auto_web/page/builder.cljc:js-lang` | REQ-PAG-006, REQ-LNG-012 |
| E-07 | **Vérifié.** La langue du cookie est acceptée sans être comparée aux langues du site : un cookie `lang=xx` donne `:xx` à la requête et le renvoie dans le cookie de réponse. | `auto_web_clj/src/auto_web/http_request/lang.clj:cookies-lang, default-be-strategy` ; `middleware.clj:wrap-add-language` | REQ-LNG-008, REQ-LNG-009 |
| E-08 | Le domaine n'entre pas dans la stratégie de langue du serveur, alors que le README et la docstring de l'espace de noms l'annoncent : `tld-lang` existe mais `default-be-strategy` ne l'appelle pas. | `auto_web_clj/src/auto_web/http_request/lang.clj:default-be-strategy` ; `README.org` | REQ-LNG-007, REQ-LNG-008 |
| E-09 | Langue par défaut incohérente : l'anglais dans le navigateur (`lang-fe/default-lang`), le français dans le traducteur d'auto-core, et celle que l'application donne côté serveur. | `auto_web_cljs/src/auto_web/lang_fe.cljs:default-lang` | REQ-LNG-012 |
| E-10 | Avant le premier pouls de la vigie (après un redémarrage), son silence n'est jamais signalé : sans pouls, l'âge vaut 0. Une vigie arrêtée avant un redémarrage du site passe donc inaperçue. | `auto_web_clj/src/auto_web/ops/vigie.clj:check!` | REQ-VIG-004 |

## Écarts au socle

| Id | Constat | Source | Exigence concernée |
|----|---------|--------|--------------------|
| E-11 | Le cookie `lang` est déposé sans les attributs `Secure` ni `SameSite`. | `auto_web_clj/src/auto_web/middleware.clj:wrap-add-language` | socle REQ-SWB-004 |
| E-12 | Plusieurs fonctions produisent du JavaScript en ligne, que la politique de sécurité du contenu du socle (`script-src 'self'`, sans `unsafe-inline`) bloque : `js-lang` (script en ligne), `update-cookie-language` (attribut `onclick`), `css-meta-preloaded` (attribut `onload`), `js-script-raw-meta`, et la carte de personne côté serveur. | `auto_web_cljc/src/auto_web/page/builder.cljc` ; `auto_web_clj/src/auto_web/http_request/lang.clj:update-cookie-language` ; `auto_web_clj/src/auto_web/page/be_structure.clj` ; `auto_web_cljc/src/auto_web/assembled/people_card.cljc` | socle REQ-SWB-005 ; REQ-PAG-004, REQ-PAG-006, REQ-PAG-007, REQ-LNG-010 |

## Dépendances et code mort

| Id | Constat | Source | Exigence concernée |
|----|---------|--------|--------------------|
| E-13 | Dépendances déclarées mais utilisées par aucun code : `sente`, `muuntaja`, `reitit` (cljc) ; `clj-http`, `http-kit`, `mount`, `ring-cors`, `ring-gzip-middleware`, `ring-headers`, `ring-ssl` (clj). `re-frame` (cljs) ne sert que dans un bloc `comment`. Chaque site qui consomme auto-web les reçoit. | `auto_web_clj/deps.edn`, `auto_web_cljc/deps.edn`, `auto_web_cljs/deps.edn` | REQ-NFR-001 |
| E-14 | `middleware/set-cookie` recopie `ring.util.response/set-cookie` ; `dark_mode.cljc` garde un bloc de JavaScript commenté. | `auto_web_clj/src/auto_web/middleware.clj:set-cookie` ; `auto_web_cljc/src/auto_web/components/dark_mode.cljc` | — |
| E-15 | Les composants d'interface, la langue et la construction de page ne sont utilisés par aucun projet du monorepo, à deux fonctions près (`merge-opts` et le stockage local, par auto-sim). Seuls les modules d'exploitation et les limites de débit servent (landing). À confirmer avec les sites clients. | recherche dans landing, agora, auto-sim et les dépôts de l'organisation | REQ-CMP-*, REQ-PAG-*, REQ-LNG-* |
