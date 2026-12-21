I'll look through the frontend project for its theme and palette, then build the icon from those colors.

I made the icon from your theme colors. It's a ping-pong paddle that doubles as a chat bubble, with the orange ball you already use beside the "PingPong" title. The background runs from `#0EA5E9` to `#2563EB`, the handle is `#DBE6FF` and the ball is `#F59E0B`. `preview.png` shows it with circle and rounded-square masks, and at small size.

**Add to the project**

Unzip `pingpong_icon.zip` and copy the files in its `res` folder into `app/src/main/res/`:

| File | Action |
|---|---|
| `drawable/ic_launcher_background.xml` | Replace |
| `drawable/ic_launcher_foreground.xml` | Replace |
| `drawable/ic_launcher_monochrome.xml` | **New file** (for Android's themed icons) |
| `drawable/ic_notification.xml` | **New file** |
| `mipmap-anydpi/ic_launcher.xml` | Replace |
| `mipmap-anydpi/ic_launcher_round.xml` | Replace |

Your manifest needs no change. The old `.webp` files in the `mipmap-*dpi` folders aren't used with your `minSdk 26`, so you can delete them. `playstore_512.png` is for a store listing and doesn't go in `res`.

**Use it in notifications**

File: `app/src/main/java/com/sifat/pingpong/notifications/AppNotifications.kt`

1. At line 14, add the second line below the existing import:

```kotlin
import com.sifat.pingpong.MainActivity
import com.sifat.pingpong.R              // add this
```

2. Replace the `setSmallIcon` line (line 54, or 55 after adding the import):

```kotlin
        val notification = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_notification)   // replaces the TODO line
            .setContentTitle(title)
```

Then rebuild and reinstall the app. If your phone still shows the old launcher icon, uninstall the app first, but note that this erases its locally stored chats.