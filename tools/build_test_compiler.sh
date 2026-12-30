#!/usr/bin/env bash
# Check out the pinned hgl-compiler revision, provision the hgraph SDK named
# by its HGRAPH_TAG, build hgl and print the HGL_TEST_CLI path. Runs on
# Linux and on macOS, under bash 3.2 or later.
#
# Usage: tools/build_test_compiler.sh [DEST]
#        tools/build_test_compiler.sh --prepare-sdk BUILD_DIR COMPILER_GIT
#        tools/build_test_compiler.sh --record-sdk BUILD_DIR
#
#   DEST  where the compiler is checked out. Default: build/test-compiler
#         under this repository. An existing checkout is moved to the pin.
#
# Environment:
#
#   HGL_TEST_COMPILER_REPO  the compiler repository to clone
#                           (default: https://github.com/hhenson/hgl-compiler.git).
#   HGL_HGRAPH_SDK          where the hgraph SDK is installed
#                           (default: .hgraph/sdk under this repository).
#   HGL_HGRAPH_DEPS         the dependency prefix the SDK is built against
#                           (default: .hgraph/deps under this repository).
#                           Made with micromamba where it does not exist.
#   CARGO_TARGET_DIR        where cargo puts build artifacts; without it the
#                           checkout's own target/ directory is used.
#
# CXX, HGL_BUILD_JOBS, MAMBA_EXE, HGL_HGRAPH_WORK_DIR, HGL_HGRAPH_INSTALL_RPATH
# and HGL_HGRAPH_BUILD_TYPE pass through to the compiler's
# scripts/provision-hgraph-sdk.sh, which describes them.
#
# Progress goes to stderr; stdout holds one line, the value of HGL_TEST_CLI.

set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
root=$(cd -- "$here/.." && pwd -P)

pin=$(cat -- "$here/test-compiler.pin")
[[ $pin =~ ^[0-9a-f]{40}$ ]] || {
    echo "build_test_compiler: $here/test-compiler.pin holds no full revision" >&2
    exit 1
}

say() {
    echo "build_test_compiler: $*" >&2
}

# `$1` as an absolute path.
absolute() {
    case $1 in
        /*) printf '%s\n' "$1" ;;
        *) printf '%s/%s\n' "$PWD" "$1" ;;
    esac
}

# Inventory the whole installed payload, including modes and symlink targets.
sdk_manifest() (
    cd -- "$1"
    export LC_ALL=C
    find sdk deps -print0 | sort -z | xargs -0 -r stat --printf '%f %N\0' --
    find sdk deps -type f -print0 | sort -z | xargs -0 -r sha256sum --
)

record_sdk() (
    local build_dir=$1 work
    [[ ! -f $build_dir/sdk-payload ]] || return 0
    work=$(mktemp "$build_dir/sdk-payload.XXXXXX")
    trap 'rm -f -- "$work"' EXIT
    sdk_manifest "$build_dir" > "$work"
    mv -f -- "$work" "$build_dir/sdk-payload"
)

# CMake's generated package exports identify the actual missing imported file.
missing_sdk_import() {
    local sdk deps path
    sdk=$(cd -- "$1" && pwd -P) || return 1
    deps=$(cd -- "$2" && pwd -P) || return 1
    while IFS= read -r path; do
        case $path in
            "$sdk"/lib/*|"$deps"/lib/*)
                if [[ -x ${path%/*} && ! -e $path ]]; then
                    return 0
                fi ;;
        esac
    done < <(awk '
        /The imported target .* references the file$/ { reading = 1; path = ""; next }
        reading && /^[[:space:]]*".*"[[:space:]]*$/ {
            path = $0
            sub(/^[[:space:]]*"/, "", path)
            sub(/"[[:space:]]*$/, "", path)
            next
        }
        reading && /^[[:space:]]*but this file does not exist\./ {
            if (path != "") print path
            reading = 0
        }
    ' "$3")
    return 1
}

prepare_sdk() (
    local build_dir=$1 compiler_git=$2
    local sdk=$build_dir/sdk deps=$build_dir/deps manifest=$build_dir/sdk-payload
    if [[ ! -e $sdk && ! -L $sdk && ! -e $deps && ! -L $deps && ! -e $manifest && ! -L $manifest ]]; then
        return 0
    fi

    if [[ ! -L $sdk && ! -L $deps && -f $sdk/hgl-sdk.txt &&
          -x $deps/bin/cmake && -x $deps/bin/ninja ]]; then
        local tag commit work status=0 reader=crates/hgl_build_tool
        tag=$(git --git-dir="$compiler_git" show "$pin:HGRAPH_TAG")
        commit=$(git --git-dir="$compiler_git" show "$pin:HGRAPH_COMMIT")
        work=$(mktemp -d "$build_dir/sdk-check.XXXXXX")
        trap 'rm -rf -- "$work"' EXIT
        git --git-dir="$compiler_git" archive "$pin" "$reader/check-sdk-stamp" \
            "$reader/src/sdk_stamp.rs" "$reader/src/bin/hgl_sdk_stamp.rs" | tar -xf - -C "$work"

        # Set up the pinned launcher's packed layout before evaluating the cache.
        mkdir -p -- "$work/target/debug"
        rustc --edition=2021 "$work/$reader/src/bin/hgl_sdk_stamp.rs" -o "$work/target/debug/hgl_sdk_stamp"
        printf '%s\n' '{}' > "$work/target/debug/programs.json"
        sh "$work/$reader/check-sdk-stamp" "$sdk/hgl-sdk.txt" "$tag" "$commit" \
            "${HGL_HGRAPH_BUILD_TYPE:-Release}" "$deps" "${HGL_HGRAPH_INSTALL_RPATH:-}" 2>"$work/stamp-error" || status=$?
        if [[ $status -eq 0 ]]; then
            if [[ -f $manifest ]]; then
                sdk_manifest "$build_dir" > "$work/payload"
                cmp -s -- "$manifest" "$work/payload" || status=$?
            elif [[ ! -f $sdk/include/hgraph/runtime/executor.h || ! -d $sdk/lib/cmake/hgraph ||
                    ! -d $deps/lib/cmake/fmt || ! -d $deps/lib/cmake/spdlog || ! -d $deps/lib/cmake/simdjson ]]; then
                status=1
            else
                # Enroll a legacy pair only after checking it against the pinned runtime.
                local jobs=${HGL_BUILD_JOBS:-4}
                if [[ ! $jobs =~ ^[1-9][0-9]*$ ]]; then
                    say "HGL_BUILD_JOBS must be a positive integer to validate the cached SDK"
                    exit 2
                fi
                git --git-dir="$compiler_git" archive "$pin" HGRAPH_TAG HGRAPH_COMMIT runtime/hgraph |
                    tar -xf - -C "$work"
                if "$deps/bin/cmake" -S "$work/runtime/hgraph" -B "$work/runtime-build" -G Ninja \
                    "-DCMAKE_MAKE_PROGRAM=$deps/bin/ninja" "-DCMAKE_BUILD_TYPE=${HGL_HGRAPH_BUILD_TYPE:-Release}" \
                    "-DHGL_HGRAPH_SDK=$sdk" "-DHGL_HGRAPH_DEPS=$deps" -DBUILD_TESTING=OFF >"$work/runtime-log" 2>&1 &&
                    "$deps/bin/cmake" --build "$work/runtime-build" --target hglrt \
                        --parallel "$jobs" >>"$work/runtime-log" 2>&1; then
                    return 0
                fi
                if missing_sdk_import "$sdk" "$deps" "$work/runtime-log"; then
                    status=1
                else
                    cat -- "$work/runtime-log" >&2
                    say "could not validate the legacy SDK in $build_dir; cached prefixes were kept"
                    exit 2
                fi
            fi
            [[ $status -ne 0 ]] || return 0
        fi
        if [[ $status -ne 1 ]]; then
            cat -- "$work/stamp-error" >&2
            say "could not validate cached SDK in $build_dir"
            exit "$status"
        fi
    fi
    say "discarding incomplete or incompatible cached SDK and dependencies in $build_dir"
    rm -f -- "$manifest"
    rm -rf -- "$sdk" "$deps"
)

main() {
    if [[ ${1:-} == --record-sdk ]]; then
        [[ $# -eq 2 && $2 == /* && $2 != / ]] || exit 2
        record_sdk "$2"
        return
    fi
    if [[ ${1:-} == --prepare-sdk ]]; then
        if [[ $# -ne 3 || $2 != /* || $2 == / ]]; then
            say "usage: $0 --prepare-sdk ABSOLUTE_BUILD_DIR COMPILER_GIT"
            exit 2
        fi
        prepare_sdk "$2" "$3"
        return
    fi
    [[ $# -le 1 ]] || {
        echo "usage: $0 [DEST]" >&2
        exit 1
    }
    local dest repo sdk deps tag
    dest=$(absolute "${1:-$root/build/test-compiler}")
    repo=${HGL_TEST_COMPILER_REPO:-https://github.com/hhenson/hgl-compiler.git}
    sdk=$(absolute "${HGL_HGRAPH_SDK:-$root/.hgraph/sdk}")
    deps=$(absolute "${HGL_HGRAPH_DEPS:-$root/.hgraph/deps}")
    export HGL_HGRAPH_SDK=$sdk
    export HGL_HGRAPH_DEPS=$deps

    # The compiler at the pin, with its submodules.
    if [[ ! -d $dest/.git ]]; then
        say "cloning $repo into $dest"
        git clone --quiet "$repo" "$dest"
    fi
    git -C "$dest" fetch --quiet origin "$pin"
    git -C "$dest" checkout --quiet --detach "$pin"
    git -C "$dest" submodule update --init --recursive --quiet

    # The SDK named by the compiler's own tag file. A whole SDK the
    # provisioning script installed for the tag is kept as it is. Its
    # progress messages come on stdout; keep them off this script's
    # stdout, which callers read as one env assignment.
    tag=$(cat -- "$dest/HGRAPH_TAG")
    say "provisioning hgraph $tag's SDK into $sdk"
    (cd "$dest" && scripts/provision-hgraph-sdk.sh "$tag" "$sdk") >&2

    # The hgl binary the editor tests run.
    say "building hgl at $pin"
    (cd "$dest" && cargo build --locked --bin hgl)

    # Cargo resolves a relative CARGO_TARGET_DIR against its working
    # directory, the checkout; resolve the binary from the same base.
    local hgl
    if [[ -n ${CARGO_TARGET_DIR:-} ]]; then
        hgl=$(cd "$dest" && absolute "$CARGO_TARGET_DIR")/debug/hgl
    else
        hgl=$dest/target/debug/hgl
    fi
    [[ -x $hgl ]] || {
        echo "build_test_compiler: no $hgl after the build" >&2
        exit 1
    }
    printf 'HGL_TEST_CLI=%s\n' "$hgl"
}

main "$@"
