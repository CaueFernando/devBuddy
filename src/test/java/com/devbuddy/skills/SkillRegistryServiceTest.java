package com.devbuddy.skills;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SkillRegistryServiceTest {

    @Test
    void parseFindOutputHandlesRealCliFormatAnsiCodesAndFiltersNonGithubEntries() {
        String sampleOutput = """
                npm notice New minor version of npm available! 10.9.0 -> 11.1.0
                \u001B[36mInstall with npx skills add <source>\u001B[0m

                \u001B[1mvercel-labs/agent-skills@vercel-react-best-practices\u001B[0m 1M installs
                └ https://skills.sh/vercel-labs/agent-skills/vercel-react-best-practices

                google-labs-code/stitch-skills@react:components 50.4K installs
                └ https://skills.sh/google-labs-code/stitch-skills/reactcomponents

                https://open.feishu.cn#@lark-event 12.1K installs
                └ https://skills.sh/feishu/lark-event

                vercel-labs/agent-skills@vercel-react-best-practices 1M installs
                └ https://skills.sh/vercel-labs/agent-skills/vercel-react-best-practices
                """;

        List<SkillRegistryService.SkillCandidate> parsed = SkillRegistryService.parseFindOutput(sampleOutput);

        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).source()).isEqualTo("vercel-labs/agent-skills@vercel-react-best-practices");
        assertThat(parsed.get(0).repo()).isEqualTo("vercel-labs/agent-skills");
        assertThat(parsed.get(0).skillName()).isEqualTo("vercel-react-best-practices");
        assertThat(parsed.get(0).installsLabel()).isEqualTo("1M installs");
        assertThat(parsed.get(0).url()).isEqualTo("https://skills.sh/vercel-labs/agent-skills/vercel-react-best-practices");

        assertThat(parsed.get(1).source()).isEqualTo("google-labs-code/stitch-skills@react:components");
        assertThat(parsed.get(1).installsLabel()).isEqualTo("50.4K installs");
        assertThat(parsed.get(1).url()).isEqualTo("https://skills.sh/google-labs-code/stitch-skills/reactcomponents");
    }

    @Test
    void parseValidSourceRejectsInjectionAndMalformedIdentifiers() {
        assertThat(SkillRegistryService.parseValidSource("acme/skills@threejs-pro"))
                .isPresent()
                .get()
                .satisfies(parts -> {
                    assertThat(parts[0]).isEqualTo("acme/skills");
                    assertThat(parts[1]).isEqualTo("threejs-pro");
                });

        assertThat(SkillRegistryService.parseValidSource("acme/skills@react:components")).isPresent();
        assertThat(SkillRegistryService.parseValidSource("acme/skills@foo; calc")).isEmpty();
        assertThat(SkillRegistryService.parseValidSource("acme/skills@foo && whoami")).isEmpty();
        assertThat(SkillRegistryService.parseValidSource("missing-at-sign")).isEmpty();
        assertThat(SkillRegistryService.parseValidSource("https://evil.com#@bad")).isEmpty();
        assertThat(SkillRegistryService.parseValidSource("a/b/c@skill")).isEmpty();
    }

    @Test
    void searchSkillsFiltersInstalledAndDeduplicatesAcrossQueries() {
        SkillRegistryService stub = new SkillRegistryService() {
            @Override
            protected CommandResult executeNpxCommand(List<String> npxArgs, int timeoutSeconds) {
                String query = npxArgs.getLast();
                if ("threejs".equals(query)) {
                    return new CommandResult(0, """
                            acme/skills@already-installed 900K installs
                            └ https://skills.sh/acme/skills/already-installed

                            acme/skills@threejs-pro 120K installs
                            └ https://skills.sh/acme/skills/threejs-pro

                            other/pack@webgl-shaders 45K installs
                            └ https://skills.sh/other/pack/webgl-shaders
                            """, false);
                }
                return new CommandResult(0, """
                        acme/skills@threejs-pro 120K installs
                        └ https://skills.sh/acme/skills/threejs-pro

                        other/pack@gltf-loader 30K installs
                        └ https://skills.sh/other/pack/gltf-loader
                        """, false);
            }
        };

        List<SkillRegistryService.SkillCandidate> results = stub.searchSkills(
                List.of("threejs", "webgl", "bad;injection"),
                Set.of("already-installed"),
                6
        );

        assertThat(results)
                .extracting(SkillRegistryService.SkillCandidate::source)
                .containsExactly(
                        "acme/skills@threejs-pro",
                        "other/pack@webgl-shaders",
                        "other/pack@gltf-loader"
                );
    }
}
