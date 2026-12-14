#import <AppKit/AppKit.h>
#include <jni.h>

// This is the test JVM's application object. The desktop and other processes are untouched.
@interface CraftovBackgroundApp : NSApplication
@end
@implementation CraftovBackgroundApp
- (BOOL)setActivationPolicy:(NSApplicationActivationPolicy)policy {
    return [super setActivationPolicy:NSApplicationActivationPolicyProhibited];
}
- (void)activateIgnoringOtherApps:(BOOL)flag {}
- (void)activate {}
@end

JNIEXPORT jboolean JNICALL Java_craftovsdl_Agent_prepare(JNIEnv *env, jclass clazz) {
    @autoreleasepool {
        if (![NSThread isMainThread] || NSApp != nil) return JNI_FALSE;
        NSApplication *app = [CraftovBackgroundApp sharedApplication];
        [app setActivationPolicy:NSApplicationActivationPolicyProhibited];
        return !app.active && app.activationPolicy == NSApplicationActivationPolicyProhibited;
    }
}

JNIEXPORT jboolean JNICALL Java_craftovsdl_Hooks_checkWindow(JNIEnv *env, jclass clazz, jlong address) {
    @autoreleasepool {
        if (![NSThread isMainThread] || !address) return JNI_FALSE;
        NSWindow *window = (__bridge NSWindow *)(void *)(intptr_t)address;
        window.ignoresMouseEvents = YES;
        return !NSApp.active && NSApp.activationPolicy == NSApplicationActivationPolicyProhibited
            && !window.isVisible && !window.isKeyWindow && window.ignoresMouseEvents;
    }
}
