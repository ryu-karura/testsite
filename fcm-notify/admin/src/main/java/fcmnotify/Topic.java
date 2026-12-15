package fcmnotify;

/** トピック。id は内部キー（FCM のトピック名）、name は表示名。 */
public record Topic(String id, String name, String description) {}
