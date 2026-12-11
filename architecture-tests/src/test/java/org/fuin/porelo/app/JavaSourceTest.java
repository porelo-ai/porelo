package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Guards the comment stripper every source scan reads through. Harm: a comment opener inside a
 * literal that swallows code, so a scan misses what it guards, or a comment that stays, so a scan
 * finds what is not there.
 */
class JavaSourceTest {

    @Test
    void aLineCommentGoesAndLeavesItsLineBreak() {
        assertThat(JavaSource.withoutComments("int a; // git here\nint b;"))
                .isEqualTo("int a; \nint b;");
        assertThat(JavaSource.withoutComments("int a; // to the end")).isEqualTo("int a; ");
    }

    @Test
    void aBlockCommentGoesAndLeavesTheLineBreaksItSpans() {
        assertThat(JavaSource.withoutComments("int a; /* git\ncommit */ int b;"))
                .isEqualTo("int a; \n int b;");
        assertThat(JavaSource.withoutComments("int a; /* open\nto the end")).isEqualTo("int a; \n");
    }

    @Test
    void aBlockCommentOnOneLineLeavesOneSpaceSoTheCodeAroundItStaysApart() {
        assertThat(JavaSource.withoutComments("int/* x */a;")).isEqualTo("int a;");
    }

    @Test
    void anEmptySourceStaysEmpty() {
        assertThat(JavaSource.withoutComments("")).isEmpty();
    }

    @Test
    void aStringHoldingACommentOpenerIsKeptAndSwallowsNothing() {
        final String source = "String a = \"/* x\"; String b = \"ssh://y\"; // tail\n";

        assertThat(JavaSource.withoutComments(source))
                .isEqualTo("String a = \"/* x\"; String b = \"ssh://y\"; \n");
    }

    @Test
    void anEscapedQuoteDoesNotEndAString() {
        assertThat(JavaSource.withoutComments("String a = \"say \\\" // git\"; // gone\n"))
                .isEqualTo("String a = \"say \\\" // git\"; \n");
    }

    @Test
    void aCharacterLiteralIsKeptWithItsEscapeAndItsQuote() {
        assertThat(JavaSource.withoutComments("char c = '\\''; // gone"))
                .isEqualTo("char c = '\\''; ");
        assertThat(JavaSource.withoutComments("char q = '\"'; // gone\nint b;"))
                .isEqualTo("char q = '\"'; \nint b;");
        assertThat(JavaSource.withoutComments("char s = '/'; char t = '*'; /* x */"))
                .isEqualTo("char s = '/'; char t = '*';  ");
    }

    @Test
    void anUnclosedStringEndsAtItsLineBreak() {
        assertThat(JavaSource.withoutComments("String a = \"open\nint b; // gone"))
                .isEqualTo("String a = \"open\nint b; ");
    }

    @Test
    void aTextBlockHoldingABlockCommentOpenerOpensNoComment() {
        final String source = "String a = \"\"\"\n  /* no comment\n  \"\"\";\nint b; // gone\n";

        assertThat(JavaSource.withoutComments(source))
                .isEqualTo("String a = \"\"\"\n  /* no comment\n  \"\"\";\nint b; \n");
    }

    @Test
    void aTextBlockHoldingALineCommentOpenerOpensNoComment() {
        final String source = "String a = \"\"\"\n  http://x\"\"\"; int b; // gone\n";

        assertThat(JavaSource.withoutComments(source))
                .isEqualTo("String a = \"\"\"\n  http://x\"\"\"; int b; \n");
    }

    @Test
    void anEscapedDelimiterDoesNotEndATextBlock() {
        final String source = "String a = \"\"\"\n  \\\"\"\" /* x // git\n  \"\"\"; // gone\n";

        assertThat(JavaSource.withoutComments(source))
                .isEqualTo("String a = \"\"\"\n  \\\"\"\" /* x // git\n  \"\"\"; \n");
    }

    @Test
    void aTextBlockHoldingAQuoteOrTwoEndsOnlyAtThree() {
        final String source = "String a = \"\"\"\n  say \"hi\" and \"\" // x\n  \"\"\"; // gone\n";

        assertThat(JavaSource.withoutComments(source))
                .isEqualTo("String a = \"\"\"\n  say \"hi\" and \"\" // x\n  \"\"\"; \n");
    }

    @Test
    void aWindowsLineBreakIsKeptWholeAfterALineCommentAndInsideABlockComment() {
        assertThat(JavaSource.withoutComments("int a; // x\r\nint b; /* y\r\n z */ int c;"))
                .isEqualTo("int a; \r\nint b; \r\n int c;");
    }

    @Test
    void aBlockCommentOpenedBySlashStarSlashEndsOnlyAtStarSlash() {
        assertThat(JavaSource.withoutComments("/*/ x */int a;")).isEqualTo(" int a;");
    }

    @Test
    void aBlockCommentDoesNotNestAndEndsAtTheFirstStarSlash() {
        assertThat(JavaSource.withoutComments("/* a /* b */ c */")).isEqualTo("  c */");
    }

    @Test
    @Timeout(5)
    void anUnclosedTextBlockAtTheEndIsKeptAsItIs() {
        final String open = "String a = \"\"\"\n  x /* y // z";
        final String escaped = "String a = \"\"\"\n  x \\";

        assertThat(JavaSource.withoutComments(open)).isEqualTo(open);
        assertThat(JavaSource.withoutComments(escaped)).isEqualTo(escaped);
    }
}
