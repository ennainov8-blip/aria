package id.ai.aria.feature.onboarding.pages

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import id.ai.aria.R
import id.ai.aria.feature.onboarding.PageScaffold
import id.ai.aria.feature.onboarding.reveal
import id.ai.aria.feature.onboarding.sims.AskScene

@Composable
fun AboutPage() {
    PageScaffold(
        title = stringResource(R.string.onboarding_about_title),
        body = stringResource(R.string.onboarding_about_body),
    ) {
        AskScene(Modifier.reveal(2))
    }
}
