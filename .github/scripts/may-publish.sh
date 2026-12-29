# shellcheck shell=bash
# Whether a run may send what it built: asked once, before the first upload, from the results of the jobs that check the
# commit. The packages are built beside those jobs, so nothing else keeps an unchecked commit from being published.
# Sourced, not run; needs jq.

. "${BASH_SOURCE[0]%/*}/publish-client.sh" || return 1

# may_publish NEEDS EVENT REF PUBLISH_ONLY PUBLISHES: refuses unless every check this run needs passed, naming each that did
# not. NEEDS is GitHub's 'needs' as JSON; PUBLISH_ONLY is the dispatch's input, PUBLISHES 'false' on a forge that takes
# the jars alone. Whatever is not known here is refused.
may_publish() {
    local needs=$1 event=$2 ref=$3 only=$4 publishes=$5 job result red=0 jobs
    case $event:$ref in
    workflow_dispatch:refs/heads/main)
        # Asked for by a person, without any test.
        [ "$only" = true ] || {
            echo "::error::a run started by hand publishes only when it is asked to publish without tests"
            return 1
        }
        jobs="native"
        [ "$publishes" = false ] || jobs="$jobs packages-arm64"
        ;;
    push:refs/heads/main | push:refs/tags/v*)
        jobs="checks build native-tests"
        [ "$publishes" = false ] || jobs="$jobs packages-arm64 legs"
        ;;
    *)
        echo "::error::a run for '$event' of '$ref' publishes nothing"
        return 1
        ;;
    esac
    for job in $jobs; do
        # The legs may be taken from a proof, with the binaries built on the runner.
        result=$(jq -er --arg job "$job" '
            if $job == "legs" and .proven.outputs.proven == "yes" and .native.result == "success" then "success"
            else .[$job].result // "not waited for" end' <<<"$needs") || {
            echo "::error::the results of this run's jobs cannot be read"
            return 1
        }
        [ "$result" = success ] || {
            echo "::error::publishing waits for the job $job, which is: $result"
            red=1
        }
    done
    # A release waits for more, and says so for itself.
    case $event:$ref in
    push:refs/tags/v*) [ "$publishes" = false ] || client_release "$needs" || red=1 ;;
    esac
    return "$red"
}

# parts_passed <ref>: reads this run's jobs from every attempt, one JSON object a line with name, conclusion and run_attempt, and
# refuses when the last attempt of a part did not pass. Repeating one part alone can turn its job's result in 'needs'
# green while another part of it stays red. The parts on arm64 hold up a release alone, as their job does.
parts_passed() {
    local ref=$1 red tests='Unit tests'
    case $ref in refs/tags/v*) tests='Unit tests( on arm64)?' ;; esac
    red=$(jq -rse --arg tests "$tests" '
        [.[] | select(.name | test("^(" + $tests + "|Native tests of the libraries) - part |^(Native build|Leg|gVisor leg) - "))]
        | if length == 0 then error("no part among the jobs") else . end
        | group_by(.name) | map(max_by(.run_attempt))
        | map(select(.conclusion != "success" and .conclusion != "skipped") | "\(.name), which is: \(.conclusion)")
        | join("\n")') || {
        echo "::error::the parts of this run's jobs cannot be read"
        return 1
    }
    [ -z "$red" ] || {
        echo "::error::publishing waits for ${red//$'\n'/; }"
        return 1
    }
}
