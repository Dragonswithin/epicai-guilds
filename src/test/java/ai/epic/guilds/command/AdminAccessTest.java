package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AdminAccessTest {
    @Test
    void opCanUseAdminCommandsWithoutExplicitPermission() {
        assertThat(AdminAccess.canUseAdminCommands(true, false)).isTrue();
    }

    @Test
    void permissionHolderCanUseAdminCommandsWithoutOp() {
        assertThat(AdminAccess.canUseAdminCommands(false, true)).isTrue();
    }

    @Test
    void normalPlayerCannotUseAdminCommands() {
        assertThat(AdminAccess.canUseAdminCommands(false, false)).isFalse();
    }
}
