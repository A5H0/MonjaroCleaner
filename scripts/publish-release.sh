#!/usr/bin/env bash
# Публикует релиз MCleaner на GitHub и прикладывает подписанный APK.
#
#   ./scripts/publish-release.sh            # спросит токен (ввод не отображается)
#   ./scripts/publish-release.sh --dry-run  # только показать, что будет сделано
#   ./scripts/publish-release.sh --check    # проверить токен и доступ, ничего не меняя
#   ./scripts/publish-release.sh --notes 1.2.1  # обновить описание выпущенного релиза из CHANGELOG.md
#
# Токен: fine-grained PAT с доступом к репозиторию и правом Contents: Read and write.
# Можно передать через переменную GITHUB_TOKEN или сохранить в ~/.config/git/mcleaner/.env
# (скрипт предложит это сам; путь меняется переменной MCLEANER_ENV).
set -euo pipefail

REPO="${REPO:-harms-danil/MonjaroCleaner}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
dry=false; check=false; notes_only=false
[[ "${1:-}" == "--dry-run" ]] && dry=true
[[ "${1:-}" == "--check" ]] && check=true
# --notes [версия]: только обновить описание уже выпущенного релиза из CHANGELOG.md.
[[ "${1:-}" == "--notes" ]] && { notes_only=true; [[ -n "${2:-}" ]] && VERSION="${2#v}"; }
VERSION="${VERSION:-$(sed -nE 's/.*versionName = "([^"]+)".*/\1/p' "$HERE/app/build.gradle.kts")}"
TAG="v$VERSION"
APK="${APK:-$HOME/Repo/github/monjaro_dev/apk_mcleaner/MCleaner-$VERSION.apk}"   # готовые APK лежат здесь; разово — APK=/путь

[[ -n "$VERSION" ]] || { echo "Не нашёл versionName в app/build.gradle.kts" >&2; exit 1; }
[[ -f "$APK" ]] || { echo "Нет файла $APK — соберите релиз: ./gradlew assembleRelease" >&2; exit 1; }
command -v jq >/dev/null || { echo "Нужен jq (brew install jq)" >&2; exit 1; }

COMMIT="$(git -C "$HERE" rev-parse HEAD)"
git -C "$HERE" fetch -q origin main 2>/dev/null || true
if ! $notes_only && ! git -C "$HERE" merge-base --is-ancestor "$COMMIT" origin/main 2>/dev/null; then
  echo "Коммит ${COMMIT:0:7} ещё не отправлен на GitHub. Сначала: git push" >&2; exit 1
fi

SHA256="$(shasum -a 256 "$APK" | cut -d' ' -f1)"
ASSET="MCleaner-$VERSION.apk"
CHANGES="$(awk -v v="$VERSION" '$0 ~ "^## \\[" v "\\]" {on=1; next} on && /^## \[/ {exit} on && /^\[/ {exit} on' "$HERE/CHANGELOG.md" 2>/dev/null | sed -e '/./,$!d')"
NOTES="$(cat <<EOF
MCleaner $VERSION — очистка памяти и кэша для магнитолы Geely Monjaro (ECARX, Android 9).

${CHANGES:+$CHANGES
}
**Установка:** скачайте \`$ASSET\` и установите через \`adb install -r $ASSET\` или с флешки.
Полный режим работает через root магнитолы или [Shizuku](https://github.com/RikkaApps/Shizuku/releases); быстрая настройка — \`scripts/setup-monjaro.sh\` (см. README).

- Минимальная версия Android: 9 (API 28)
- В интернет ходит только за обновлениями (GitHub)
- SHA-256: \`$SHA256\`

На реальной магнитоле ещё не проверено — чек-лист в README.
EOF
)"

echo "Репозиторий: $REPO"
echo "Релиз:       $TAG на коммите ${COMMIT:0:7}"
echo "Файл:        $APK ($(du -h "$APK" | cut -f1 | tr -d ' '), sha256 ${SHA256:0:12}…)"
if $dry; then echo; echo "$NOTES"; exit 0; fi

ENV_FILE="${MCLEANER_ENV:-$HOME/.config/git/mcleaner/.env}"   # вне репозитория, права 600
if [[ -f "$ENV_FILE" && "$(stat -f %Lp "$ENV_FILE")" != 600 ]]; then
  chmod 600 "$ENV_FILE" && echo "Права на $ENV_FILE исправлены на 600"
fi
if [[ -z "${GITHUB_TOKEN:-}" && -f "$ENV_FILE" ]]; then
  GITHUB_TOKEN="$(sed -nE 's/^GITHUB_TOKEN=["'\'']?([^"'\'']*)["'\'']?$/\1/p' "$ENV_FILE" | tail -1)"
  [[ -n "$GITHUB_TOKEN" ]] && echo "Токен взят из .env"
fi
save_token=false
if [[ -z "${GITHUB_TOKEN:-}" ]]; then
  read -rsp "GitHub-токен: " GITHUB_TOKEN; echo
  read -rp "Сохранить токен в .env, чтобы не вводить в следующий раз? [y/N] " ans
  [[ "$ans" == [yYдД]* ]] && save_token=true
fi
[[ -n "$GITHUB_TOKEN" ]] || { echo "Токен пустой" >&2; exit 1; }
if $save_token; then
  ( umask 077; mkdir -p "$(dirname "$ENV_FILE")"; grep -v '^GITHUB_TOKEN=' "$ENV_FILE" 2>/dev/null > "$ENV_FILE.tmp" || true
    echo "GITHUB_TOKEN=$GITHUB_TOKEN" >> "$ENV_FILE.tmp"; mv "$ENV_FILE.tmp" "$ENV_FILE" )
  chmod 600 "$ENV_FILE"
  echo "Токен сохранён в $ENV_FILE (вне репозитория, доступ только у вас)"
fi

api() { # $1 метод, $2 url, остальное — доп. аргументы curl
  # Токен идёт заголовком из подстановки, а не аргументом: в списке процессов (ps) его не видно.
  local m="$1" u="$2"; shift 2
  curl -sS -X "$m" "$u" \
    -H @<(printf 'Authorization: Bearer %s\n' "$GITHUB_TOKEN") \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" "$@"
}

# The list (not /releases/tags/…) also finds a draft left by an interrupted run. An API error is an object, not a list.
find_release() {
  api GET "https://api.github.com/repos/$REPO/releases?per_page=50" \
    | jq --arg t "$TAG" 'if type=="array" then (first(.[] | select(.tag_name==$t)) // {}) else error("GitHub: \(.message // .)") end'
}

if $check; then
  repo="$(api GET "https://api.github.com/repos/$REPO")"
  [[ "$(jq -r '.full_name // empty' <<<"$repo")" != "" ]] || { echo "✗ Токен не работает: $(jq -r '.message // .' <<<"$repo")" >&2; exit 1; }
  echo "✓ Токен принят, вход как: $(api GET https://api.github.com/user | jq -r '.login // "не удалось узнать (норма для fine-grained токена с ограниченным доступом)"')"
  [[ "$(jq -r '.permissions.push // false' <<<"$repo")" == true ]] \
    && echo "✓ Есть право записи в $REPO — релизы публиковать можно" \
    || { echo "✗ Нет права записи в $REPO (нужно Contents: Read and write)" >&2; exit 1; }
  now="$(find_release)" || { echo "Не удалось получить список релизов" >&2; exit 1; }
  echo "Релиз $TAG сейчас: $(jq -r 'if .id then (if .draft then "черновик" else "есть" end) + ", файлов: \(.assets|length)" else "нет" end' <<<"$now")"
  exit 0
fi

# Ищем и опубликованный релиз, и черновик, оставшийся от прерванного запуска.
existing="$(find_release)" || { echo "Не удалось получить список релизов" >&2; exit 1; }
if $notes_only; then
  id="$(jq -r '.id // empty' <<<"$existing")"
  [[ -n "$id" ]] || { echo "Релиза $TAG нет" >&2; exit 1; }
  r="$(api PATCH "https://api.github.com/repos/$REPO/releases/$id" -d "$(jq -n --arg notes "$NOTES" '{body:$notes}')")"
  [[ "$(jq -r '.id // empty' <<<"$r")" != "" ]] || { echo "Не удалось обновить описание: $(jq -r '.message // .' <<<"$r")" >&2; exit 1; }
  echo "Описание $TAG обновлено: $(jq -r '.html_url' <<<"$r")"
  exit 0
fi

if [[ "$(jq -r '.id // empty' <<<"$existing")" != "" ]]; then
  release="$existing"
  echo "Релиз $TAG уже есть$( [[ "$(jq -r '.draft' <<<"$release")" == true ]] && echo " (черновик)") — заменю файл и описание."
else
  # Черновик: /releases/latest не покажет релиз без APK, пока файл не загружен и не проверен.
  body="$(jq -n --arg tag "$TAG" --arg c "$COMMIT" --arg name "MCleaner $VERSION" --arg notes "$NOTES" \
    '{tag_name:$tag, target_commitish:$c, name:$name, body:$notes, draft:true, prerelease:false}')"
  release="$(api POST "https://api.github.com/repos/$REPO/releases" -d "$body")"
  [[ "$(jq -r '.id // empty' <<<"$release")" != "" ]] || { echo "Не удалось создать релиз: $(jq -r '.message // .' <<<"$release")" >&2; exit 1; }
  echo "Черновик $TAG создан."
fi
release_id="$(jq -r '.id' <<<"$release")"

# Новый файл грузим под временным именем: старый удаляется, только когда новый уже на месте и проверен.
size="$(stat -f %z "$APK")"
TMP_ASSET="$ASSET.uploading"
stale="$(jq -r --arg n "$TMP_ASSET" '.assets[]? | select(.name==$n) | .id' <<<"$release")"
[[ -n "$stale" ]] && api DELETE "https://api.github.com/repos/$REPO/releases/assets/$stale" >/dev/null
upload="$(api POST "https://uploads.github.com/repos/$REPO/releases/$release_id/assets?name=$TMP_ASSET" \
  -H "Content-Type: application/vnd.android.package-archive" --data-binary "@$APK")"
new_id="$(jq -r '.id // empty' <<<"$upload")"
[[ -n "$new_id" && "$(jq -r '.state' <<<"$upload")" == uploaded && "$(jq -r '.size' <<<"$upload")" == "$size" ]] \
  || { echo "Не удалось загрузить APK: $(jq -r '.message // .' <<<"$upload")" >&2; exit 1; }

old_asset="$(jq -r --arg n "$ASSET" '.assets[]? | select(.name==$n) | .id' <<<"$release")"
if [[ -n "$old_asset" ]]; then
  echo "Файл $ASSET уже был — заменяю."
  api DELETE "https://api.github.com/repos/$REPO/releases/assets/$old_asset" >/dev/null
fi
renamed="$(api PATCH "https://api.github.com/repos/$REPO/releases/assets/$new_id" -d "$(jq -n --arg n "$ASSET" '{name:$n}')")"
[[ "$(jq -r '.name // empty' <<<"$renamed")" == "$ASSET" ]] || { echo "Не удалось переименовать файл: $(jq -r '.message // .' <<<"$renamed")" >&2; exit 1; }

# Описание (с SHA-256 этого файла) — только после замены файла: приложение сверяет файл с этим хешем.
final="$(api PATCH "https://api.github.com/repos/$REPO/releases/$release_id" -d "$(jq -n --arg notes "$NOTES" '{body:$notes, draft:false}')")"
[[ "$(jq -r '.draft' <<<"$final")" == false ]] || { echo "Не удалось опубликовать релиз: $(jq -r '.message // .' <<<"$final")" >&2; exit 1; }
echo "Релиз $TAG опубликован."
# Ссылка из ответа на публикацию: пока релиз был черновиком, GitHub давал адрес вида …/download/untagged-…/
url="$(jq -r --arg n "$ASSET" '.assets[]? | select(.name==$n) | .browser_download_url' <<<"$final")"

echo "Готово: $(jq -r '.html_url' <<<"$final")"
echo "APK:    $url"
