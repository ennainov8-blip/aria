package id.ai.aria.system.shell;

import android.os.Bundle;

interface IShellService {
    void destroy() = 16777114;

    Bundle run(String command, long timeoutMs) = 1;
}
