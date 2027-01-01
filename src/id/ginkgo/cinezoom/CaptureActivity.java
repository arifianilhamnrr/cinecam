package id.ginkgo.cinezoom;

/**
 * Standard launch-mode entry point for third-party ACTION_IMAGE_CAPTURE / ACTION_VIDEO_CAPTURE
 * intents (e.g. WhatsApp, Telegram) so startActivityForResult delivers RESULT_OK cleanly instead
 * of being canceled by MainActivity's singleTask launchMode.
 */
public class CaptureActivity extends MainActivity {
}
