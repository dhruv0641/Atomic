package com.friday.assistant.tools.di

import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.core.AlarmTimerTool
import com.friday.assistant.tools.core.CalendarTool
import com.friday.assistant.tools.core.CallContactTool
import com.friday.assistant.tools.core.ConnectivityTool
import com.friday.assistant.tools.core.ContactsTool
import com.friday.assistant.tools.core.DismissNotificationTool
import com.friday.assistant.tools.core.DisplayControlTool
import com.friday.assistant.tools.core.EmailTool
import com.friday.assistant.tools.core.FileManagerTool
import com.friday.assistant.tools.core.ForgetMemoryTool
import com.friday.assistant.tools.core.MediaControlTool
import com.friday.assistant.tools.core.NavigationTool
import com.friday.assistant.tools.core.OpenAppTool
import com.friday.assistant.tools.core.ReadNotificationsTool
import com.friday.assistant.tools.core.RecallMemoryTool
import com.friday.assistant.tools.core.RememberFactTool
import com.friday.assistant.tools.core.ReminderTool
import com.friday.assistant.tools.core.ReplyNotificationTool
import com.friday.assistant.tools.core.ScreenControlTool
import com.friday.assistant.tools.core.SendSmsTool
import com.friday.assistant.tools.core.ShareContentTool
import com.friday.assistant.tools.core.SocialMessageTool
import com.friday.assistant.tools.core.SystemDiagnosticsTool
import com.friday.assistant.tools.core.TorchTool
import com.friday.assistant.tools.core.VolumeTool
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class ToolsModule {

    @Binds @IntoSet abstract fun bindTorchTool(impl: TorchTool): FridayTool
    @Binds @IntoSet abstract fun bindVolumeTool(impl: VolumeTool): FridayTool
    @Binds @IntoSet abstract fun bindMediaControlTool(impl: MediaControlTool): FridayTool
    @Binds @IntoSet abstract fun bindAlarmTimerTool(impl: AlarmTimerTool): FridayTool
    @Binds @IntoSet abstract fun bindOpenAppTool(impl: OpenAppTool): FridayTool
    @Binds @IntoSet abstract fun bindOpenWhatsAppChatTool(impl: com.friday.assistant.tools.core.OpenWhatsAppChatTool): FridayTool
    @Binds @IntoSet abstract fun bindNavigationTool(impl: NavigationTool): FridayTool
    @Binds @IntoSet abstract fun bindCallContactTool(impl: CallContactTool): FridayTool
    @Binds @IntoSet abstract fun bindSendSmsTool(impl: SendSmsTool): FridayTool
    @Binds @IntoSet abstract fun bindCalendarTool(impl: CalendarTool): FridayTool
    @Binds @IntoSet abstract fun bindReminderTool(impl: ReminderTool): FridayTool
    @Binds @IntoSet abstract fun bindRememberFactTool(impl: RememberFactTool): FridayTool
    @Binds @IntoSet abstract fun bindRecallMemoryTool(impl: RecallMemoryTool): FridayTool
    @Binds @IntoSet abstract fun bindForgetMemoryTool(impl: ForgetMemoryTool): FridayTool
    @Binds @IntoSet abstract fun bindReadNotificationsTool(impl: ReadNotificationsTool): FridayTool
    @Binds @IntoSet abstract fun bindReplyNotificationTool(impl: ReplyNotificationTool): FridayTool
    @Binds @IntoSet abstract fun bindDismissNotificationTool(impl: DismissNotificationTool): FridayTool
    @Binds @IntoSet abstract fun bindScreenControlTool(impl: ScreenControlTool): FridayTool
    @Binds @IntoSet abstract fun bindSocialMessageTool(impl: SocialMessageTool): FridayTool
    @Binds @IntoSet abstract fun bindConnectivityTool(impl: ConnectivityTool): FridayTool
    @Binds @IntoSet abstract fun bindDisplayControlTool(impl: DisplayControlTool): FridayTool
    @Binds @IntoSet abstract fun bindSystemDiagnosticsTool(impl: SystemDiagnosticsTool): FridayTool
    @Binds @IntoSet abstract fun bindShareContentTool(impl: ShareContentTool): FridayTool
    @Binds @IntoSet abstract fun bindContactsTool(impl: ContactsTool): FridayTool
    @Binds @IntoSet abstract fun bindFileManagerTool(impl: FileManagerTool): FridayTool
    @Binds @IntoSet abstract fun bindEmailTool(impl: EmailTool): FridayTool
    @Binds @IntoSet abstract fun bindReadBarcodeTool(impl: com.friday.assistant.tools.vision.ReadBarcodeTool): FridayTool
    @Binds @IntoSet abstract fun bindReadImageTextTool(impl: com.friday.assistant.tools.vision.ReadImageTextTool): FridayTool
    @Binds @IntoSet abstract fun bindReadPdfTool(impl: com.friday.assistant.tools.documents.ReadPdfTool): FridayTool
}
