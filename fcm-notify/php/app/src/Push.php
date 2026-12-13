<?php

declare(strict_types=1);

namespace FcmNotify;

use Kreait\Firebase\Contract\Messaging;
use Kreait\Firebase\Factory;
use Kreait\Firebase\Messaging\CloudMessage;
use Kreait\Firebase\Messaging\Notification;

/** FCM 送信・トピック購読（サービスアカウント未設定なら MOCK）。 */
final class Push
{
    private ?Messaging $messaging = null;

    public function __construct(private readonly Settings $settings)
    {
        if ($settings->fcmServiceAccount !== null) {
            $this->messaging = (new Factory())->withServiceAccount($settings->fcmServiceAccount)->createMessaging();
        }
    }

    public function enabled(): bool
    {
        return $this->messaging !== null;
    }

    public function mode(): string
    {
        return $this->enabled() ? 'FCM' : 'MOCK';
    }

    /** @return array{mode: string, id: ?string} */
    public function send(string $title, string $body): array
    {
        if ($this->messaging === null) {
            return ['mode' => 'MOCK', 'id' => null];
        }
        $message = CloudMessage::new()
            ->toTopic($this->settings->fcmTopic)
            ->withNotification(Notification::create($title, $body));
        $result = $this->messaging->send($message);
        return ['mode' => 'FCM', 'id' => $result['name'] ?? null];
    }

    /** @return array{success: bool, errors: list<string>} */
    public function subscribe(string $token): array
    {
        $result = $this->messaging?->subscribeToTopic($this->settings->fcmTopic, [$token]) ?? [];
        $status = $result[$this->settings->fcmTopic][$token] ?? 'UNKNOWN';
        return ['success' => $status === 'OK', 'errors' => $status === 'OK' ? [] : [(string) $status]];
    }
}
