## Description

<!-- Development PRs target master. Promotion PRs follow master → staging → prod. -->

<!-- Décrivez le changement, le contexte et le ticket lié -->

## Type de changement

- [ ] feat
- [ ] fix
- [ ] chore/docs/refacto
- [ ] security fix

## Utilisation de l'IA

<!-- Cochez exactement une des deux premières cases. La troisième est obligatoire si l'IA a été utilisée. -->

- [ ] Cette PR n'utilise pas d'outils d'IA générative.
- [ ] J'ai utilisé des outils d'IA générative pour contribuer à cette PR.
- [ ] Je confirme avoir relu, compris et validé les modifications proposées par l'IA.

## Checklist DevSecOps

- [ ] Tests unitaires/intégration ajoutés ou mis à jour (`./mvnw verify` OK en local)
- [ ] Pas de secrets ajoutés (vérifié avec `gitleaks detect --config security/.gitleaks.toml`)
- [ ] Analyse dépendances OK (pas de CVE critique ignorée sans suppression justifiée dans `security/owasp-suppressions.xml`)
- [ ] Dockerfile / compose / terraform validés si modifiés (`docker build`, `terraform validate`)
- [ ] Endpoints exposés documentés (OpenAPI) et couverts par les règles ZAP si API publique modifiée
- [ ] Migration Flyway testée en montée ET descente si schéma modifié (`src/main/resources/db/migration/`)

## Preuves

<!-- logs, captures, lien vers run CI -->
