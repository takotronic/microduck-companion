package org.microduck.companion.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Automated Click-Path Test Suite for Microduck v1.0.0.
 * Runs exclusively in the isolated `org.microduck.companion.uitest` sandbox flavor so
 * production `org.microduck.companion` pairing keys, API keys, DB & models are NEVER touched!
 */
@RunWith(AndroidJUnit4::class)
class MicroduckClickPathTest {

  @get:Rule
  val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun path01_homeScreen_isMinimal_noChatInput_noModelOrRouteClutter() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("ente_talk_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("ente_volume_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("mode_btn_ruhe").assertIsDisplayed()
    composeTestRule.onNodeWithTag("mode_btn_kopf").assertIsDisplayed()
    composeTestRule.onNodeWithTag("mode_btn_laufen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("ente_quick_quak").performScrollTo().assertIsDisplayed()

    // Verify removed clutter does NOT exist on ENTE home screen!
    composeTestRule.onNodeWithText("Schreib deiner Ente…", substring = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("MIKRO:", substring = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("OPENAI LIVE").assertDoesNotExist()
  }

  @Test
  fun path02_volumeOverlay_opensAdjustsAndCloses() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("ente_volume_button").performClick()
    composeTestRule.onNodeWithTag("volume_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("volume_value_text").assertTextContains("75%")

    composeTestRule.onNodeWithTag("volume_plus_button").performClick()
    composeTestRule.onNodeWithTag("volume_value_text").assertTextContains("85%")

    composeTestRule.onNodeWithTag("volume_preset_mute").performClick()
    composeTestRule.onNodeWithTag("volume_value_text").assertTextContains("0%")

    composeTestRule.onNodeWithTag("volume_toggle_handsfree").performClick()
    composeTestRule.onNodeWithTag("volume_close_button").performClick()
    composeTestRule.onNodeWithTag("volume_dialog").assertDoesNotExist()
  }

  @Test
  fun path03_movementModes_walkingIsDefaultAndOneTapSwitchWorksWithoutNagDialog() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    // Movement (LAUFEN) is active by default — zero nagging floor dialog!
    composeTestRule.onNodeWithTag("mode_explanation_text").assertTextContains("LAUFEN", substring = true)

    // Switch to RUHE and KOPF in 1 tap
    composeTestRule.onNodeWithTag("mode_btn_ruhe").performClick()
    composeTestRule.onNodeWithTag("mode_explanation_text").assertTextContains("RUHE", substring = true)

    composeTestRule.onNodeWithTag("mode_btn_kopf").performClick()
    composeTestRule.onNodeWithTag("walk_confirm_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("mode_explanation_text").assertTextContains("KOPF", substring = true)

    // Back to LAUFEN in 1 tap with zero nagging confirmation dialog!
    composeTestRule.onNodeWithTag("mode_btn_laufen").performClick()
    composeTestRule.onNodeWithTag("walk_confirm_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("mode_explanation_text").assertTextContains("LAUFEN", substring = true)
  }

  @Test
  fun path04_steuernTab_cleanLayout_driveModeEnablesDirectly() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_steuern").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("steuern_camera_box").assertIsDisplayed()
    composeTestRule.onNodeWithText("DIREKTER SPRACHBEFEHL").assertDoesNotExist()

    composeTestRule.onNodeWithTag("steuern_joystick_mode_drive").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("walk_confirm_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("steuern_wake_motors_button").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun path05_settingsAccordions_switchAiModel_audioRoute_andTheme() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("tab_ente").assertDoesNotExist()
    composeTestRule.onNodeWithTag("acc_ai_content").assertDoesNotExist()
    composeTestRule.onNodeWithTag("acc_audio_content").assertDoesNotExist()

    // Open Audio accordion & toggle mic to phone
    composeTestRule.onNodeWithTag("acc_audio_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("acc_audio_content").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_route_mic_phone").performScrollTo().performClick()

    // Open AI accordion & verify Local/Gemini/OpenAI controls
    composeTestRule.onNodeWithTag("acc_ai_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("acc_ai_content").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_ai_gemini").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("settings_ai_local").performScrollTo().performClick()

    // Open Theme accordion & switch theme
    composeTestRule.onNodeWithTag("acc_theme_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("settings_theme_toggle").performScrollTo().performClick()

    // Close Settings -> BottomBar returns
    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("tab_ente").assertIsDisplayed()
  }

  @Test
  fun path06_settingsDiagnostics_statusCheckIncrementsCleanly() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_diag_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("status_text").performScrollTo()
      .assertTextEquals("Status: Bereit (Diagnose, Motoren in Ruhe)")
    composeTestRule.onNodeWithTag("status_toggle_button").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("status_text").performScrollTo()
      .assertTextEquals("Status: Lokal geprüft (Klick #1)")
  }

  @Test
  fun path07_spielenTab_playModeGating_stopButton_andOfflineGames() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_spielen").performClick()
    composeTestRule.onNodeWithText("DUFLEX-NEUGIER TESTEN").assertDoesNotExist()

    // Laser starts directly in 1 tap -> Spiel stoppen appears!
    composeTestRule.onNodeWithTag("spielen_mode_laser").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("walk_confirm_dialog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("spielen_stop_mode_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("spielen_stop_mode_button").performClick()
    composeTestRule.onNodeWithTag("spielen_stop_mode_button").assertDoesNotExist()

    // Offline pet game
    composeTestRule.onNodeWithTag("spielen_game_missing").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("spielen_game_output").performScrollTo().assertTextContains("Häferl", substring = true)
    composeTestRule.onNodeWithTag("spielen_game_missing_eval").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("spielen_game_output").performScrollTo().assertTextContains("Schlüssel", substring = true)
  }

  @Test
  fun path08_merkenTab_germanActionChips_andObjectMemory() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_merken").performClick()
    composeTestRule.onNodeWithTag("merken_trick_preview_button").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("merken_trick_confirm_button").performScrollTo().performClick()
    composeTestRule.onNodeWithText("Professor → Kopf schief, Nicken", substring = true)
      .performScrollTo().assertIsDisplayed()

    composeTestRule.onNodeWithTag("merken_object_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("merken_object_input").performTextInput("Blaues Häferl")
    composeTestRule.onNodeWithTag("merken_object_save_button").performScrollTo().performClick()
    composeTestRule.onNodeWithText("☕ Blaues Häferl", substring = true).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun path09_emergencyStop_alwaysReachableFromEveryTabAndSettings() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_steuern").performClick()
    composeTestRule.onNodeWithTag("stop_button").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag("steuern_reply_text").performScrollTo().assertTextContains("Stopp", substring = true)

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("stop_button").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag("settings_button").performClick()
    // Closing Settings preserves current tab (STEUERN), and switching to ENTE shows STOPP reply
    composeTestRule.onNodeWithTag("steuern_reply_text").performScrollTo().assertTextContains("Stopp", substring = true)
    composeTestRule.onNodeWithTag("tab_ente").performClick()
    composeTestRule.onNodeWithTag("ente_reply_bubble").assertTextContains("Stopp", substring = true)
  }

  @Test
  fun path10_onboardingTutorial_reopenFromSettings_stepThroughAndFinish() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    // Open Settings -> Accordion 5 -> Reopen 5-step interactive tutorial
    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_theme_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("settings_reopen_onboarding").performScrollTo().performClick()

    composeTestRule.onNodeWithTag("onboarding_overlay").assertIsDisplayed()
    // Step 0 (Language) -> 1 (Welcome) -> 2 (Safety) -> 3 (LAN & QR) -> 4 (AI) -> 5 (Audio & Finish)
    composeTestRule.onNodeWithTag("onboarding_lang_de").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_scan_lan").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("onboarding_qr_btn").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_audio_wizard_btn").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("onboarding_finish_btn").performScrollTo().performClick()

    composeTestRule.onNodeWithTag("onboarding_overlay").assertDoesNotExist()
    composeTestRule.onNodeWithTag("ente_talk_button").assertIsDisplayed()
  }

  @Test
  fun path11_connectionCenter_lanDiscovery_andAudioWizardOpenAndClose() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    // Accordion 1 opens by default when hasSetupCode == false
    composeTestRule.onNodeWithTag("conn_discover_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithText("Demo-Ente", substring = true).performScrollTo().assertIsDisplayed()

    // Open 1-Click Audio Bridge Wizard Overlay & close cleanly
    composeTestRule.onNodeWithTag("audio_wizard_open_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("audio_wizard_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("wizard_port22_pill").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("wizard_close_btn").performClick()
    composeTestRule.onNodeWithTag("audio_wizard_overlay").assertDoesNotExist()
  }

  @Test
  fun path12_multiProviderHub_selectAnthropicAndSplitAudioVsVisionModels() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_ai_header").performScrollTo().performClick()

    // Select Anthropic from the 8-provider hub, run connection test, and assign Claude to Chat slot
    composeTestRule.onNodeWithTag("provider_chip_anthropic").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("provider_test_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("provider_test_status").performScrollTo().assertTextContains("Verbunden", substring = true)
    composeTestRule.onNodeWithTag("slot_audio_model_anthropic_claude-sonnet-4-6").performScrollTo().performClick()

    // Independently switch to Gemini and assign Gemini Helium ONLY to Vision slot!
    composeTestRule.onNodeWithTag("provider_chip_gemini").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("slot_vision_model_gemini_gemini-helium").performScrollTo().performClick()

    // Verify independent split routing summary: Chat=Anthropic, Vision=Gemini Helium!
    composeTestRule.onNodeWithTag("slot_audio_active_label").performScrollTo()
      .assertTextContains("claude-sonnet-4-6", substring = true)
    composeTestRule.onNodeWithTag("slot_vision_active_label").performScrollTo()
      .assertTextContains("gemini-helium", substring = true)
  }

  @Test
  fun path13_controllerHelpAndConfigurator_viewsModesAndBindings() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_steuern").performClick()
    composeTestRule.onNodeWithTag("steuern_sub_controller").performScrollTo().performClick()

    // Switch Controller Illustration views (Front -> Top -> Detail) and Layout (Nintendo -> Xbox)
    composeTestRule.onNodeWithTag("ctrl_view_top").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_view_detail").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_view_front").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_layout_xbox").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_layout_nintendo").performScrollTo().performClick()

    // Toggle through all 4 D-Pad movement modes
    composeTestRule.onNodeWithTag("ctrl_mode_head").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_mode_head_and_move").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_mode_body_and_head").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_mode_move").performScrollTo().performClick()

    // Switch to Configurator sub-tab & verify profiles + binding rows
    composeTestRule.onNodeWithTag("ctrl_subtab_config").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ctrl_bind_row_x").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("ctrl_profile_builtin_haustier").performScrollTo().assertIsDisplayed()

    // Switch to Offline Guides sub-tab
    composeTestRule.onNodeWithTag("ctrl_subtab_guides").performScrollTo().performClick()
    composeTestRule.onNodeWithText("Gegenstand aufheben", substring = true).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun path14_attentionTracking_modesAndFollowWalkSafetyGate() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_steuern").performClick()
    composeTestRule.onNodeWithTag("steuern_sub_attention").performScrollTo().performClick()

    // Activate biometric-free LOOK_AT_ME head gaze mode
    composeTestRule.onNodeWithTag("attn_mode_LOOK_AT_ME").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("attn_reset_neutral_btn").performScrollTo().performClick()

    // Select FOLLOW_ME -> requires explicit walk safety confirmation checkbox!
    composeTestRule.onNodeWithTag("attn_mode_FOLLOW_ME").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("attn_follow_walk_confirm").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("attn_follow_activate_btn").performScrollTo().performClick()

    // STOPP immediately cancels attention mode
    composeTestRule.onNodeWithTag("stop_button").performClick()
    composeTestRule.onNodeWithTag("attn_mode_OFF").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun path15_skillsHub_controlCatalogAndVisualSequenceBuilder() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_skills").performClick()
    composeTestRule.onNodeWithTag("skills_tab_control").assertIsDisplayed()

    // Open Discover catalog & inspect real skill card detail overlay
    composeTestRule.onNodeWithTag("skills_tab_discover").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("skill_catalog_card_object-grasp-v2").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("skill_detail_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("skill_detail_close_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("skill_detail_overlay").assertDoesNotExist()

    // Open Custom Skills & Visual Sequence Builder -> load & save Professor sequence
    composeTestRule.onNodeWithTag("skills_tab_custom").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("skills_import_saf_btn").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("seq_load_professor_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("seq_editor_save_btn").performScrollTo().performClick()
  }

  @Test
  fun path16_robotSettingsInspector_multiDuckAndExpertToggle() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_robot_settings_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("acc_robot_settings_content").assertIsDisplayed()
    composeTestRule.onNodeWithTag("duck_switcher_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_expert_toggle").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("settings_section_attention").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("setting_info_follow.memory_ms").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("setting_info_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("setting_info_close_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("setting_info_overlay").assertDoesNotExist()
  }

  @Test
  fun path17_languageSwitcher_allFiveLanguagesLiveRerender() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    val checks = listOf(
      Triple("lang_chip_en", "STOP", "DUCK"),
      Triple("lang_chip_fr", "STOP", "CANARD"),
      Triple("lang_chip_es", "PARAR", "PATO"),
      Triple("lang_chip_zh", "急停", "小鸭"),
      Triple("lang_chip_de", "STOPP", "ENTE"),
    )

    checks.forEachIndexed { idx, (chipTag, expectedStop, expectedDuckTab) ->
      composeTestRule.onNodeWithTag("settings_button").performClick()
      if (idx == 0) {
        composeTestRule.onNodeWithTag("acc_theme_header").performScrollTo().performClick()
      }
      composeTestRule.onNodeWithTag(chipTag).performScrollTo().performClick()
      composeTestRule.onNodeWithTag("stop_button").assertTextContains(expectedStop, substring = true)
      // Close Settings and verify localized BottomBar tab label
      composeTestRule.onNodeWithTag("settings_button").performClick()
      composeTestRule.onNodeWithTag("tab_ente").assertTextContains(expectedDuckTab, substring = true)
    }
  }

  @Test
  fun path18_helpAndTroubleshootingCenter_openSearchSwitchTabsAndQuickAction() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    // Open Help Center via TopBar '?' button
    composeTestRule.onNodeWithTag("help_button").performClick()
    composeTestRule.onNodeWithTag("help_center_overlay").assertIsDisplayed()

    // Live search filters chapters cleanly
    composeTestRule.onNodeWithTag("help_search_input").performScrollTo().performTextReplacement("QR")
    composeTestRule.onNodeWithTag("help_chapter_setup").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("help_search_clear_btn").performScrollTo().performClick()

    // Switch to Troubleshooting tab & trigger 1-tap quick action
    composeTestRule.onNodeWithTag("help_tab_troubleshoot").performClick()
    composeTestRule.onNodeWithTag("help_troubleshoot_not_found").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("help_quick_action_not_found").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("help_center_overlay").assertDoesNotExist()
    composeTestRule.onNodeWithTag("acc_pairing_content").assertIsDisplayed()

    // Reopen Help Center & close cleanly
    composeTestRule.onNodeWithTag("help_button").performClick()
    composeTestRule.onNodeWithTag("help_center_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("help_close_btn").performClick()
    composeTestRule.onNodeWithTag("help_center_overlay").assertDoesNotExist()
  }

  @Test
  fun path19_onboardingStep0LanguagePicker_andTutorialCompletion() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_theme_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("settings_reopen_onboarding").performScrollTo().performClick()

    composeTestRule.onNodeWithTag("onboarding_overlay").assertIsDisplayed()
    // Pick English on Step 0 and verify live English rerender
    composeTestRule.onNodeWithTag("onboarding_lang_en").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().assertTextContains("NEXT", substring = true)

    // Switch back to German and complete tutorial
    composeTestRule.onNodeWithTag("onboarding_lang_de").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().assertTextContains("WEITER", substring = true)
    repeat(5) {
      composeTestRule.onNodeWithTag("onboarding_next_btn").performScrollTo().performClick()
    }
    composeTestRule.onNodeWithTag("onboarding_finish_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_overlay").assertDoesNotExist()
    composeTestRule.onNodeWithTag("ente_talk_button").assertIsDisplayed()
  }

  @Test
  fun path20_qrScannerOverlay_andBackupValidation() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("settings_button").performClick()
    // Open QR Scanner Overlay & close cleanly
    composeTestRule.onNodeWithTag("conn_qr_scan_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("qr_scanner_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("qr_scanner_close_btn").performClick()
    composeTestRule.onNodeWithTag("qr_scanner_overlay").assertDoesNotExist()

    // Open Backup Accordion & validate passphrase + encrypted export
    composeTestRule.onNodeWithTag("acc_backup_header").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("acc_backup_content").assertIsDisplayed()

    composeTestRule.onNodeWithTag("backup_pass_input").performScrollTo().performTextInput("123")
    composeTestRule.onNodeWithTag("backup_export_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("backup_sync_output").performScrollTo().assertTextContains("Fehler", substring = true)

    composeTestRule.onNodeWithTag("backup_pass_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("backup_pass_input").performTextInput("microduck-safe-2026")
    composeTestRule.onNodeWithTag("backup_export_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("backup_sync_output").performScrollTo().assertTextContains("Verschlüsselter Export", substring = true)
  }

  @Test
  fun path21_pocketModeAndProactivePet_toggleOnHomeScreen() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    // Toggle Pocket Mode and Proactive Living Companion on Tab 1 (ENTE)
    composeTestRule.onNodeWithTag("ente_pocket_toggle").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("ente_pocket_toggle").assertTextContains("AUS", substring = true)
    composeTestRule.onNodeWithTag("ente_pocket_toggle").performClick()
    composeTestRule.onNodeWithTag("ente_pocket_toggle").assertTextContains("AN", substring = true)

    composeTestRule.onNodeWithTag("ente_proactive_toggle").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("ente_proactive_toggle").assertTextContains("AUS", substring = true)
    composeTestRule.onNodeWithTag("ente_proactive_toggle").performClick()
    composeTestRule.onNodeWithTag("ente_proactive_toggle").assertTextContains("AN", substring = true)

    // Toggle Pocket Mode off cleanly
    composeTestRule.onNodeWithTag("ente_pocket_toggle").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("ente_pocket_toggle").assertTextContains("AUS", substring = true)

    // Verify Auto-Reconnect toggle in Settings Accordion 1 (Verbindung)
    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("settings_auto_reconnect_toggle").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_auto_reconnect_toggle").performClick()
    composeTestRule.onNodeWithTag("settings_auto_reconnect_toggle").performClick()
  }

  @Test
  fun path22_episodicMemoryAndUnifiedTrick_saveAndDisplay() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    // Tab 5 (MERKEN): add grounded episodic memory & verify offline visual object buttons
    composeTestRule.onNodeWithTag("tab_merken").performClick()
    composeTestRule.onNodeWithTag("merken_episodic_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("merken_episode_input").performScrollTo().performTextInput("Gemeinsam im Garten gespielt")
    composeTestRule.onNodeWithTag("merken_episode_save_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithText("Gemeinsam im Garten gespielt", substring = true).performScrollTo().assertIsDisplayed()

    composeTestRule.onNodeWithTag("merken_visual_learn_btn").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("merken_visual_recognize_btn").performScrollTo().assertIsDisplayed()

    // Tab 3 (SKILLS -> Eigene): save unified trick with voice trigger word -> bridges to MERKEN routines!
    composeTestRule.onNodeWithTag("tab_skills").performClick()
    composeTestRule.onNodeWithTag("skills_tab_custom").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("seq_editor_name_input").performScrollTo().performTextReplacement("Morgen-Gruß")
    composeTestRule.onNodeWithTag("seq_voice_trigger_input").performScrollTo().performTextReplacement("Guten Morgen")
    composeTestRule.onNodeWithTag("seq_editor_save_btn").performScrollTo().performClick()

    composeTestRule.onNodeWithTag("tab_merken").performClick()
    composeTestRule.onNodeWithText("Guten Morgen →", substring = true).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun path23_speechPlayAnd3dToys_startNextAndPraise() {
    composeTestRule.setContent { MainScreen(emptyList()) }

    composeTestRule.onNodeWithTag("tab_spielen").performClick()
    composeTestRule.onNodeWithTag("spielen_speech_play_card").performScrollTo().assertIsDisplayed()

    // Verify all 4 Bambu Lab A1 3D-printed play token badges are rendered
    composeTestRule.onNodeWithText("🔴 Würfel", substring = true).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("🔵 Becher", substring = true).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("🟡 Stern", substring = true).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("🟢 Ring", substring = true).performScrollTo().assertIsDisplayed()

    // Start Vocab Explorer, advance to next prompt card, switch to 3D Memory & trigger Praise
    composeTestRule.onNodeWithTag("speech_play_VOCAB_EXPLORER").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("speech_play_prompt").performScrollTo().assertTextContains("Roter Würfel", substring = true)

    composeTestRule.onNodeWithTag("speech_play_next_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("speech_play_prompt").performScrollTo().assertTextContains("Blauer Becher", substring = true)

    composeTestRule.onNodeWithTag("speech_play_MEMORY_3D").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("speech_play_prompt").performScrollTo().assertTextContains("Würfel", substring = true)

    composeTestRule.onNodeWithTag("speech_play_praise_btn").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("tab_ente").performClick()
    composeTestRule.onNodeWithTag("ente_reply_bubble").assertTextContains("Brav", substring = true)
  }
}
