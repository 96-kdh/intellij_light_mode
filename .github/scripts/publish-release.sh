#!/usr/bin/env bash
set -euo pipefail

version=${1:?Expected the verified package version}
if [[ ! $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Invalid package version: $version" >&2
  exit 1
fi
tag="v$version"
repo=${GITHUB_REPOSITORY:?}
commit=${GITHUB_SHA:?}

# The authenticated releases list includes drafts left by an interrupted upload.
release_state=$(gh api --paginate "repos/$repo/releases?per_page=100" \
  --jq ".[] | select(.tag_name == \"$tag\") | if .draft then .target_commitish else \"published\" end")
if [[ $release_state == published ]]; then
  echo "$tag is already published."
  exit 0
fi
if [[ -n $release_state && $release_state != "$commit" ]]; then
  echo "The existing $tag draft targets $release_state. This build verified $commit." >&2
  exit 1
fi
if git show-ref --verify --quiet "refs/tags/$tag" && [[ $(git rev-parse "refs/tags/$tag^{commit}") != "$commit" ]]; then
  echo "The existing tag $tag points to a different commit than $commit." >&2
  exit 1
fi

dist=build/distributions
plugin="lightedit-folder-$version.zip"
windows="lightedit-folder-$version-windows-x64.zip"
setup="lightedit-folder-$version-setup.exe"
# package.ps1 records binary hashes with two spaces and Windows line endings.
checksums=$(cd "$dist" && sha256sum --binary "$plugin" "$windows" "$setup" | sed 's/ \*/  /')
diff -u <(printf '%s\n' "$checksums" | sort) <(sed 's/\r$//' "$dist/SHA256SUMS" | sort)

if [[ -z $release_state ]]; then
  notes=".github/release-notes/$version.md"
  note_args=(--generate-notes)
  if [[ -f $notes ]]; then note_args=(--notes-file "$notes"); fi
  gh release create "$tag" --repo "$repo" --target "$commit" --draft \
    --title "LightEdit Folder $version" "${note_args[@]}"
fi
gh release upload "$tag" --repo "$repo" "$dist/$setup" "$dist/$windows" "$dist/$plugin" "$dist/SHA256SUMS" --clobber
gh release edit "$tag" --repo "$repo" --draft=false
