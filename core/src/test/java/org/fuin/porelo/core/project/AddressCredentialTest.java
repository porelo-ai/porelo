package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Guards what an address is told to hold. Harm: a password taken for a part of the address and so
 * written into a file, printed, or made a repository's name.
 */
class AddressCredentialTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://example.org/demo.git",
                "https://example.org:8443/demo.git?token=x",
                "https://[2001:db8::1]:8443/demo.git",
                "https://[fe80::1%25eth0]/demo.git",
                "ssh://[fe80::1%eth0]/demo.git",
                "ssh://example.org/demo.git",
                "example.org:acme/demo.git",
                "[2001:db8::1]:demo.git",
                "demo.git",
                "/srv/me@work/a:b/demo.git",
                "./me@work/demo.git",
                "repos/me@work/demo.git",
                "repos/me@work/you@home/demo.git",
                "../me@work/a%40b.git",
                "file:///srv/me@work/demo.git"
            })
    void an_address_without_a_user_part_or_a_local_path_holds_none(String address) {
        assertThat(AddressCredential.of(address)).as(address).isEqualTo(AddressCredential.NONE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@example.org:acme/demo.git",
                "bob@example.org:demo.git",
                "git@[2001:db8::1]:demo.git",
                "ssh://git@example.org/demo.git",
                "SSH://git@example.org:22/demo.git",
                "git+ssh://git@[fe80::1%25eth0]:22/demo.git"
            })
    void a_plain_ssh_user_is_told_from_a_credential(String address) {
        assertThat(AddressCredential.of(address)).as(address).isEqualTo(AddressCredential.SSH_USER);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://bob:marker@example.org/demo.git",
                "HTTPS://bob:marker@example.org/demo.git",
                "https://marker@example.org/demo.git",
                "https://bob:one@marker@example.org:8443/demo.git",
                "https://bob:one%40marker%2Ftwo@example.org/demo.git",
                "https://bob%3Amarker@example.org/demo.git",
                "https://bob:marker@[2001:db8::1]:8443/demo.git",
                "https://bob:marker@example.org",
                "https://bob:marker@example.org/demo.git?token=marker",
                "https://bob:one\nmarker@example.org/demo.git",
                "ssh://git:marker@example.org:22/demo.git",
                "git%3Amarker@example.org:demo.git"
            })
    void a_credential_that_ends_before_the_host_is_separable(String address) {
        assertThat(AddressCredential.of(address))
                .as(address)
                .isEqualTo(AddressCredential.SEPARABLE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "bob:marker@example.org",
                "bob:marker@example.org:acme/demo.git",
                "bob:mark/marker@example.org:acme/demo.git",
                "marker@example.org",
                "marker@example.org/demo.git",
                "marker#rest@example.org:demo.git",
                "git@example.org:marker@example.net:demo.git",
                "bob:marker%40example.org",
                "https://bob:pa/marker@example.org/demo.git",
                "https://bob:12/marker@example.org/demo.git",
                "https://marker/rest@example.org/demo.git",
                "https://bob:marker#rest@example.org/demo.git",
                "https://bob:marker?rest@example.org/demo.git",
                "https://bob:one@marker/two@example.org/demo.git",
                "https://bob:marker%40example.org/demo.git",
                "https://bob:pa/marker%40example.org/demo.git",
                "https://bob:marker/demo.git",
                "https://bob%3Amarker/demo.git",
                "HTTPS://bob%3amarker:8443/demo.git",
                "https://bob%2Fmarker",
                "https://[bob%3Amarker]/demo.git",
                "https://[fe80::1%3Amarker]/demo.git",
                "ssh://git@bob%3Amarker/demo.git",
                "https://bob@example.org:marker/demo.git",
                "ssh://git@bob%3Amarker%40example.org/demo.git",
                "ssh://git:pa/marker@example.org/demo.git",
                "file://bob:marker/x@example.org/demo.git",
                "file:////bob:marker@example.org/demo.git",
                "hg::https://bob:marker@example.org/demo.git",
                "https:/bob:marker@example.org/demo.git",
                "//bob:marker@example.org/demo.git",
                "//token/marker@example.org/demo.git",
                "https%3A//token/marker@example.org/demo.git",
                "bob%3Apa/marker@example.org/demo.git",
                "token/marker%40example.org/demo.git",
                "bob:pa/marker@example.org/demo.git",
                "\u00a0https://bob:marker@example.org/demo.git"
            })
    void a_password_that_may_stand_anywhere_is_unclear(String address) {
        assertThat(AddressCredential.of(address)).as(address).isEqualTo(AddressCredential.UNCLEAR);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                " https://bob:marker@example.org/demo.git\n",
                "https://bob:one@marker@example.org:8443/demo.git",
                "https://bob:one%40marker%2Ftwo@example.org/demo.git",
                "https://bob%3Amarker@example.org/demo.git",
                "https://bob:marker@[2001:db8::1]:8443/demo.git",
                "https://bob:marker@example.org",
                "https://bob:marker@:80/demo.git",
                "file://bob:marker@example.org/demo.git",
                "ssh://git:marker@example.org:22/demo.git",
                "git%3Amarker@example.org:demo.git",
                "git%3Amarker@[2001:db8::1]:demo.git"
            })
    void a_separable_credential_is_left_out_whole(String address) {
        final String kept = AddressCredential.without(address);

        assertThat(kept).as(address).isNotNull().doesNotContain("marker");
        assertThat(AddressCredential.of(kept))
                .as("what is kept of %s", address)
                .isIn(AddressCredential.NONE, AddressCredential.SSH_USER);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://bob:pa/marker@example.org/demo.git",
                "bob:marker@example.org",
                "hg::https://bob:marker@example.org/demo.git",
                "//bob:marker@example.org/demo.git"
            })
    void nothing_is_kept_of_an_unclear_address(String address) {
        assertThat(AddressCredential.without(address)).as(address).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://example.org/demo.git",
                "git@example.org:acme/demo.git",
                "/srv/me@work/a:b/demo.git",
                "file:///srv/me@work/demo.git",
                ""
            })
    void an_address_without_a_credential_is_kept_as_it_stands(String address) {
        assertThat(AddressCredential.without(address)).isEqualTo(address);
    }
}
