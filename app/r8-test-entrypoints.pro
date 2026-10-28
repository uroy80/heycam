# The app's R8 rules for the device-test build only (-Pheycam.testBuildType=release, PLAN D23), on top of
# proguard-rules.pro. The tests run against the app as it ships: heycam's code, Kotlin, kotlinx.coroutines and
# kotlinx.serialization stay shrunk, optimised and obfuscated. The test APK is built against this build's mapping, so
# names may change; these rules only stop R8 from removing or rewriting what the test APK calls.
#
# Keep it to that. After changing a device test, run
#   ./gradlew -Pheycam.testBuildType=release :app:assembleRelease :app:assembleReleaseAndroidTest
#   python3 -I scripts/check-test-apk.py
# which prints anything the tests need that R8 removed, as rules to add below.

# Hilt generates the tests' own components inside the test APK. They call the app's generated factories, module
# providers, member injectors and ViewModel keys, implement its injector interfaces, and run on the Dagger runtime.
-keep,allowobfuscation class heycam.**_*Factory { *; }
-keep,allowobfuscation class heycam.**_Factory_Impl { *; }
-keep,allowobfuscation class heycam.**_MembersInjector { *; }
-keep,allowobfuscation interface heycam.**_GeneratedInjector { *; }
-keep,allowobfuscation class heycam.**_HiltModules* { *; }
-keep class dagger.** { *; }
-keep class javax.inject.** { *; }

# FakeScannerLauncher (:core:testing) replaces the ML Kit scanner in every Hilt device test.
-keep,allowobfuscation interface heycam.core.scanner.ScannerLauncher { <methods>; }

# What the tests call in heycam: EndToEndTest drives the data, domain and export layers; AppManifestTest reads the
# licence list; EntryPointsTest builds the tile intent; FakeScannerLauncher stages its sample pages.
-keep,allowobfuscation class heycam.app.entry.ScanTileService {
    heycam.app.entry.ScanTileService$Companion Companion;
}
-keep,allowobfuscation class heycam.app.entry.ScanTileService$Companion {
    android.content.Intent scanIntent(android.content.Context);
}
-keep,allowobfuscation class heycam.core.common.StagingArea {
    java.io.File newStagedFile(java.lang.String);
}
-keep,allowobfuscation class heycam.core.data.DocumentRepository {
    java.lang.Object deleteForever(java.util.List,kotlin.coroutines.Continuation);
    java.lang.Object restore(java.util.List,kotlin.coroutines.Continuation);
    java.lang.Object search(heycam.core.model.SearchQuery,kotlin.coroutines.Continuation);
    java.lang.Object trash(java.util.List,kotlin.coroutines.Continuation);
    kotlinx.coroutines.flow.Flow observeDocument-1S7AcUM(long);
    kotlinx.coroutines.flow.Flow observeTrash();
}
-keep,allowobfuscation class heycam.core.data.FileStore {
    java.io.File exportDir();
}
-keep,allowobfuscation class heycam.core.data.ScanSessionStore {
    java.lang.Object create(heycam.core.model.ImportTarget,java.util.List,kotlin.coroutines.Continuation);
    java.lang.Object get(java.lang.String,kotlin.coroutines.Continuation);
    java.lang.Object update(heycam.core.model.ScanSession,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class heycam.core.data.SettingsRepository {
    java.lang.Object update(kotlin.jvm.functions.Function1,kotlin.coroutines.Continuation);
    kotlinx.coroutines.flow.Flow getSettings();
}
-keep,allowobfuscation class heycam.core.domain.CommitResult {
    long getDocumentId-_C2Ljos();
}
-keep,allowobfuscation class heycam.core.domain.PageProcessor {
    java.lang.Object awaitIdle(java.util.Collection,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class heycam.core.domain.ScanImporter {
    java.lang.Object commit(heycam.core.model.ScanSession,kotlin.coroutines.Continuation);
    java.lang.Object stage(java.util.List,heycam.core.model.PageOrigin,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class heycam.core.domain.StageResult {
    int getRejected();
    java.util.List getImages();
}
-keep,allowobfuscation class heycam.core.domain.TextModels {
    kotlinx.coroutines.flow.Flow download(java.util.Set);
}
-keep,allowobfuscation class heycam.core.export.ExportResult$ReadyToShare {
    android.content.Intent getChooser();
}
-keep,allowobfuscation class heycam.core.export.ExportService {
    java.lang.Object export$default(heycam.core.export.ExportService,heycam.core.export.ExportRequest,heycam.core.export.ExportTarget,kotlin.jvm.functions.Function1,kotlin.coroutines.Continuation,int,java.lang.Object);
}
-keep,allowobfuscation class heycam.core.model.Document {
    java.util.List getPages();
}
-keep,allowobfuscation class heycam.core.model.DocumentId {
    heycam.core.model.DocumentId box-impl(long);
    long unbox-impl();
}
-keep,allowobfuscation class heycam.core.model.DocumentSummary {
    long getId-_C2Ljos();
}
-keep,allowobfuscation class heycam.core.model.ExportOptions {
    heycam.core.model.ExportFormat getFormat();
    void <init>(heycam.core.model.ExportFormat,heycam.core.model.SizePreset,heycam.core.model.PageSize,heycam.core.model.Margin,boolean,java.util.List,java.lang.String,heycam.core.model.Password,boolean,java.lang.String,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowobfuscation class heycam.core.model.ImportTarget$NewDocument {
    void <init>(java.lang.String,heycam.core.model.FolderId,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowobfuscation class heycam.core.model.Page {
    heycam.core.model.ImageInfo getRender();
    heycam.core.model.PageEdits getEdits();
    heycam.core.model.TextStatus getTextStatus();
}
-keep,allowobfuscation class heycam.core.model.PageEdits {
    heycam.core.model.PageEdits copy$default(heycam.core.model.PageEdits,heycam.core.model.Rotation,heycam.core.model.PageFilter,heycam.core.model.Quad,heycam.core.model.Adjustments,int,java.lang.Object);
    heycam.core.model.PageFilter getFilter();
}
-keep,allowobfuscation class heycam.core.model.ScanSession {
    heycam.core.model.ScanSession copy$default(heycam.core.model.ScanSession,java.lang.String,heycam.core.model.ImportTarget,java.util.List,java.time.Instant,int,java.lang.Object);
    java.lang.String getId();
    java.util.List getPages();
}
-keep,allowobfuscation class heycam.core.model.SearchHit$TextHit {
    heycam.core.model.DocumentSummary getDocument();
}
-keep,allowobfuscation class heycam.core.model.SearchQuery {
    void <init>(java.lang.String,heycam.core.model.FolderId,boolean,int,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowobfuscation class heycam.core.model.Settings {
    heycam.core.model.Settings copy$default(heycam.core.model.Settings,heycam.core.model.ThemeSetting,heycam.core.model.OcrScript,boolean,heycam.core.model.PageFilter,heycam.core.model.ExportOptions,int,heycam.core.model.AppLockSettings,boolean,boolean,int,java.lang.Object);
}
-keep,allowobfuscation class heycam.core.model.StagedPage {
    heycam.core.model.PageEdits getEdits();
    heycam.core.model.StagedPage copy$default(heycam.core.model.StagedPage,heycam.core.model.StagedImage,heycam.core.model.PageEdits,int,java.lang.Object);
}
-keep,allowobfuscation class heycam.core.scanner.ScanRequest {
    java.lang.Integer getPageLimit();
}
-keep,allowobfuscation class heycam.core.scanner.ScanStart$Immediate {
    void <init>(heycam.core.scanner.ScanResult);
}
-keep,allowobfuscation class heycam.feature.settings.LicenceText$Asset {
    java.lang.String getPath();
}
-keep,allowobfuscation class heycam.feature.settings.OpenSourceComponent {
    heycam.feature.settings.LicenceText getText();
}
-keep,allowobfuscation class heycam.feature.settings.OpenSourceLicences {
    heycam.feature.settings.OpenSourceLicences INSTANCE;
    java.util.List getComponents();
}

# Account-sync (design §3.6, §3.7). CryptoOnR8Test drives TinkKeyVault on the real Keystore; FakeAccountModule and
# FakeSyncModule (:core:testing) replace the account and backup bindings in every Hilt device test, so their fakes
# call the account, backup and crypto types.
-keep,allowobfuscation class heycam.core.account.AccountRepository {
    <methods>;
    java.lang.Object deleteAccount(kotlin.coroutines.Continuation);
    java.lang.Object signOut(kotlin.coroutines.Continuation);
}
-keep class heycam.core.account.AuthError
-keep,allowobfuscation class heycam.core.account.AuthError
-keep,allowobfuscation class heycam.core.account.AuthError$AccountGone {
    heycam.core.account.AuthError$AccountGone INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$EmailInUse {
    heycam.core.account.AuthError$EmailInUse INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$GoogleUnavailable {
    heycam.core.account.AuthError$GoogleUnavailable INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$InvalidEmail {
    heycam.core.account.AuthError$InvalidEmail INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$LinkWithPassword {
    void <init>(java.lang.String);
}
-keep,allowobfuscation class heycam.core.account.AuthError$Offline {
    heycam.core.account.AuthError$Offline INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$SignInAgain {
    heycam.core.account.AuthError$SignInAgain INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$WeakPassword {
    heycam.core.account.AuthError$WeakPassword INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthError$WrongAccount {
    void <init>(java.lang.String);
}
-keep,allowobfuscation class heycam.core.account.AuthError$WrongCredentials {
    heycam.core.account.AuthError$WrongCredentials INSTANCE;
}
-keep,allowobfuscation class heycam.core.account.AuthResult
-keep,allowobfuscation class heycam.core.account.AuthResult$Done {
    void <init>(java.lang.Object);
}
-keep,allowobfuscation class heycam.core.account.AuthResult$Failed {
    heycam.core.account.AuthError getError();
    void <init>(heycam.core.account.AuthError);
}
-keep class heycam.core.account.Entitlement
-keep,allowobfuscation class heycam.core.account.Entitlement {
    heycam.core.account.Entitlement$Companion Companion;
}
-keep,allowobfuscation class heycam.core.account.Entitlement$Companion {
    heycam.core.account.Entitlement getFREE();
}
-keep,allowobfuscation class heycam.core.account.EntitlementRepository {
    <methods>;
}
-keep,allowobfuscation class heycam.core.account.GoogleIdToken {
    java.lang.String getEmail();
    void <init>(java.lang.String,java.lang.String);
}
-keep,allowobfuscation class heycam.core.account.PhoneCredentials
-keep,allowobfuscation class heycam.core.common.Clock {
    <methods>;
    java.time.Instant now();
}
-keep class heycam.core.crypto.BackupKeys
-keep,allowobfuscation class heycam.core.crypto.BackupKeys {
    byte[] openRecord(java.lang.String,byte[]);
    byte[] openTombstone(java.lang.String,byte[]);
    byte[] sealDeviceLabel(java.lang.String,heycam.core.crypto.DeviceLabel);
    byte[] sealRecord(java.lang.String,byte[]);
    byte[] sealTombstone(java.lang.String,byte[]);
    heycam.core.crypto.DeviceLabel openDeviceLabel(java.lang.String,byte[]);
    long decryptBlob(java.lang.String,java.io.InputStream,java.io.OutputStream);
    long encryptBlob(java.lang.String,java.io.InputStream,java.io.OutputStream);
}
-keep class heycam.core.crypto.DeviceLabel
-keep,allowobfuscation class heycam.core.crypto.DeviceLabel {
    void <init>(java.lang.String,java.lang.String);
}
-keep,allowobfuscation class heycam.core.crypto.KeyCheck$Current {
    heycam.core.crypto.KeyCheck$Current INSTANCE;
}
-keep,allowobfuscation class heycam.core.crypto.KeyCheck$Rotated {
    void <init>(int);
}
-keep,allowobfuscation class heycam.core.crypto.KeyRotation {
    heycam.core.crypto.ServerKeys getServerKeys();
}
-keep,allowobfuscation class heycam.core.crypto.NewBackup {
    heycam.core.crypto.RecoveryKey getRecoveryKey();
    heycam.core.crypto.ServerKeys getServerKeys();
    java.lang.String getBackupId();
}
-keep class heycam.core.crypto.ParsedRecoveryKey
-keep,allowobfuscation class heycam.core.crypto.ParsedRecoveryKey$Valid {
    heycam.core.crypto.RecoveryKey getKey();
}
-keep class heycam.core.crypto.RecoveryKey
-keep,allowobfuscation class heycam.core.crypto.RecoveryKey {
    heycam.core.crypto.RecoveryKey$Companion Companion;
    java.lang.String formatted();
}
-keep,allowobfuscation class heycam.core.crypto.RecoveryKey$Companion {
    heycam.core.crypto.ParsedRecoveryKey parse(java.lang.String);
}
-keep,allowobfuscation class heycam.core.crypto.Restore$Opened
-keep class heycam.core.crypto.ServerKeys
-keep,allowobfuscation class heycam.core.crypto.TinkKeyVault {
    java.lang.Object adoptEpoch(java.lang.String,java.lang.String,int,kotlin.coroutines.Continuation);
    java.lang.Object check(java.lang.String,heycam.core.crypto.ServerKeys,kotlin.coroutines.Continuation);
    java.lang.Object createBackup(java.lang.String,kotlin.coroutines.Continuation);
    java.lang.Object forget(java.lang.String,kotlin.coroutines.Continuation);
    java.lang.Object restore(java.lang.String,heycam.core.crypto.RecoveryKey,heycam.core.crypto.ServerKeys,kotlin.coroutines.Continuation);
    java.lang.Object rotate(java.lang.String,heycam.core.crypto.ServerKeys,kotlin.coroutines.Continuation);
    java.lang.Object unlock(java.lang.String,java.lang.String,kotlin.coroutines.Continuation);
    void <init>(java.io.File,heycam.core.crypto.LocalKeyWrap,kotlinx.coroutines.CoroutineDispatcher,heycam.core.common.HeycamLog,java.security.SecureRandom,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowobfuscation class heycam.core.crypto.Unlock$Unlocked {
    heycam.core.crypto.BackupKeys getKeys();
}
-keep class heycam.core.domain.account.Account
-keep,allowobfuscation class heycam.core.domain.account.Account {
    java.lang.String getEmail();
    void <init>(java.lang.String,java.lang.String,boolean,java.util.Set);
}
-keep,allowobfuscation class heycam.core.domain.account.AccountState$SignedIn {
    heycam.core.domain.account.Account getAccount();
    void <init>(heycam.core.domain.account.Account);
}
-keep,allowobfuscation class heycam.core.domain.account.SignInMethod {
    heycam.core.domain.account.SignInMethod GOOGLE;
    heycam.core.domain.account.SignInMethod PASSWORD;
}
-keep,allowobfuscation class heycam.core.domain.backup.BackupState$Deleting {
    void <init>(java.time.Instant);
}
-keep,allowobfuscation class heycam.core.domain.backup.BackupState$UpToDate {
    void <init>(java.time.Instant);
}
-keep,allowobfuscation class heycam.core.sync.BackupController {
    <methods>;
}
-keep,allowobfuscation class heycam.core.sync.BackupDevice {
    java.lang.String getId();
    void <init>(java.lang.String,java.lang.String,boolean,java.time.Instant);
}
-keep class heycam.core.sync.BackupError
-keep,allowobfuscation class heycam.core.sync.BackupError
-keep,allowobfuscation class heycam.core.sync.BackupError$Auth {
    void <init>(heycam.core.account.AuthError);
}
-keep,allowobfuscation class heycam.core.sync.BackupError$Failed {
    heycam.core.sync.BackupError$Failed INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.BackupError$Offline {
    heycam.core.sync.BackupError$Offline INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.BackupError$Unavailable {
    heycam.core.sync.BackupError$Unavailable INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.BackupOptions {
    heycam.core.sync.BackupOptions copy$default(heycam.core.sync.BackupOptions,boolean,boolean,int,java.lang.Object);
    void <init>(boolean,boolean,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowobfuscation class heycam.core.sync.BackupResult$Done {
    heycam.core.sync.BackupResult$Done INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.BackupResult$Failed
-keep,allowobfuscation class heycam.core.sync.DevicesResult$Failed {
    void <init>(heycam.core.sync.BackupError);
}
-keep,allowobfuscation class heycam.core.sync.DevicesResult$Loaded {
    void <init>(java.util.List,int);
}
-keep,allowobfuscation class heycam.core.sync.KeyConfirmResult$Failed {
    void <init>(heycam.core.sync.BackupError);
}
-keep,allowobfuscation class heycam.core.sync.KeyConfirmResult$Mismatch {
    heycam.core.sync.KeyConfirmResult$Mismatch INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.KeyConfirmResult$Saved {
    heycam.core.sync.KeyConfirmResult$Saved INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.KeyEntryResult$Failed {
    void <init>(heycam.core.sync.BackupError);
}
-keep,allowobfuscation class heycam.core.sync.KeyEntryResult$Typo {
    heycam.core.sync.KeyEntryResult$Typo INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.KeyEntryResult$Unlocked {
    heycam.core.sync.KeyEntryResult$Unlocked INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.KeyEntryResult$WrongKey {
    heycam.core.sync.KeyEntryResult$WrongKey INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.ShownRecoveryKey {
    java.util.List getGroups();
    void <init>(java.util.List);
}
-keep,allowobfuscation class heycam.core.sync.SyncScheduler {
    <methods>;
}
-keep,allowobfuscation class heycam.core.sync.TurnOnResult
-keep,allowobfuscation class heycam.core.sync.TurnOnResult$Failed {
    void <init>(heycam.core.sync.BackupError);
}
-keep,allowobfuscation class heycam.core.sync.TurnOnResult$On {
    heycam.core.sync.TurnOnResult$On INSTANCE;
}
-keep,allowobfuscation class heycam.core.sync.TurnOnResult$ShowRecoveryKey {
    heycam.core.sync.TurnOnResult$ShowRecoveryKey INSTANCE;
}

# AndroidX classes the app ships and the test libraries call: the runner traces, ActivityScenario waits on futures,
# and EndToEndTest reads share intents.
-keep,allowobfuscation class androidx.concurrent.futures.CallbackToFutureAdapter {
    com.google.common.util.concurrent.ListenableFuture getFuture(androidx.concurrent.futures.CallbackToFutureAdapter$Resolver);
}
-keep,allowobfuscation class androidx.concurrent.futures.CallbackToFutureAdapter$Completer {
    boolean set(java.lang.Object);
    boolean setException(java.lang.Throwable);
}
-keep,allowobfuscation class androidx.concurrent.futures.CallbackToFutureAdapter$Resolver
-keep,allowobfuscation class androidx.concurrent.futures.ResolvableFuture {
    androidx.concurrent.futures.ResolvableFuture create();
    boolean set(java.lang.Object);
    boolean setException(java.lang.Throwable);
    void addListener(java.lang.Runnable,java.util.concurrent.Executor);
}
-keep,allowobfuscation class androidx.core.content.IntentCompat {
    java.lang.Object getParcelableExtra(android.content.Intent,java.lang.String,java.lang.Class);
    java.util.ArrayList getParcelableArrayListExtra(android.content.Intent,java.lang.String,java.lang.Class);
}
# The test APK has its own Guava; CallbackToFutureAdapter must hand back the interface by its own name.
-keep interface com.google.common.util.concurrent.ListenableFuture
-keep,allowobfuscation class androidx.tracing.Trace {
    void beginSection(java.lang.String);
    void endSection();
    void forceEnableAppTracing();
}

# Kotlin and kotlinx.coroutines functions the test code calls (Kotlin compiles some of them into every suspend
# function). Multifile facades such as CollectionsKt inherit them from their parts, which R8 names separately.
-keep,allowobfuscation class kotlin.LazyKt
-keep,allowobfuscation class kotlin.LazyKt__LazyJVMKt {
    kotlin.Lazy lazy(kotlin.jvm.functions.Function0);
}
-keep,allowobfuscation class kotlin.Result {
    java.lang.Object constructor-impl(java.lang.Object);
    kotlin.Result$Companion Companion;
}
-keep,allowobfuscation class kotlin.ResultKt {
    java.lang.Object createFailure(java.lang.Throwable);
    void throwOnFailure(java.lang.Object);
}
-keep,allowobfuscation class kotlin.TuplesKt {
    kotlin.Pair to(java.lang.Object,java.lang.Object);
}
-keep,allowobfuscation class kotlin.UInt {
    int constructor-impl(int);
}
-keep,allowobfuscation class kotlin.collections.AbstractIterator {
    void <init>();
    void done();
    void setNext(java.lang.Object);
}
-keep,allowobfuscation class kotlin.collections.ArraysKt {
    java.lang.Object first(java.lang.Object[]);
}
-keep,allowobfuscation class kotlin.collections.ArraysKt___ArraysJvmKt {
    byte[] copyOfRange(byte[],int,int);
}
-keep,allowobfuscation class kotlin.collections.ArraysKt___ArraysKt {
    java.lang.Object first(java.lang.Object[]);
    java.util.Set toSet(java.lang.Object[]);
}
-keep,allowobfuscation class kotlin.collections.CollectionsKt
-keep,allowobfuscation class kotlin.collections.CollectionsKt__CollectionsJVMKt {
    java.util.List listOf(java.lang.Object);
}
-keep,allowobfuscation class kotlin.collections.CollectionsKt__CollectionsKt {
    java.util.List emptyList();
    java.util.List listOf(java.lang.Object[]);
    java.util.List listOfNotNull(java.lang.Object);
}
-keep,allowobfuscation class kotlin.collections.CollectionsKt__IteratorsJVMKt {
    java.util.Iterator iterator(java.util.Enumeration);
}
-keep,allowobfuscation class kotlin.collections.CollectionsKt__MutableCollectionsKt {
    boolean addAll(java.util.Collection,java.lang.Iterable);
}
-keep,allowobfuscation class kotlin.collections.CollectionsKt___CollectionsKt {
    java.lang.Object last(java.util.List);
    java.lang.Object single(java.util.List);
    java.lang.String joinToString$default(java.lang.Iterable,java.lang.CharSequence,java.lang.CharSequence,java.lang.CharSequence,int,java.lang.CharSequence,kotlin.jvm.functions.Function1,int,java.lang.Object);
    java.util.List distinct(java.lang.Iterable);
    java.util.List plus(java.util.Collection,java.lang.Object[]);
    java.util.List take(java.lang.Iterable,int);
    java.util.List toList(java.lang.Iterable);
}
-keep,allowobfuscation class kotlin.collections.MapsKt
-keep,allowobfuscation class kotlin.collections.MapsKt__MapWithDefaultKt {
    java.lang.Object getOrImplicitDefaultNullable(java.util.Map,java.lang.Object);
}
-keep,allowobfuscation class kotlin.collections.MapsKt__MapsJVMKt {
    int mapCapacity(int);
}
-keep,allowobfuscation class kotlin.collections.MapsKt__MapsKt {
    java.lang.Object getValue(java.util.Map,java.lang.Object);
    java.util.Map mapOf(kotlin.Pair[]);
}
-keep,allowobfuscation class kotlin.collections.SetsKt {
    java.util.Set emptySet();
}
-keep,allowobfuscation class kotlin.collections.SetsKt__SetsJVMKt {
    java.util.Set setOf(java.lang.Object);
}
-keep,allowobfuscation class kotlin.collections.SetsKt__SetsKt {
    java.util.Set emptySet();
    java.util.Set setOf(java.lang.Object[]);
}
-keep,allowobfuscation class kotlin.collections.SetsKt___SetsKt {
    java.util.Set minus(java.util.Set,java.lang.Iterable);
    java.util.Set plus(java.util.Set,java.lang.Object);
}
-keep,allowobfuscation class kotlin.coroutines.ContinuationKt {
    kotlin.coroutines.Continuation createCoroutine(kotlin.jvm.functions.Function1,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlin.coroutines.intrinsics.IntrinsicsKt
-keep,allowobfuscation class kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsJvmKt {
    kotlin.coroutines.Continuation intercepted(kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsKt {
    java.lang.Object getCOROUTINE_SUSPENDED();
}
-keep,allowobfuscation class kotlin.coroutines.jvm.internal.Boxing {
    java.lang.Boolean boxBoolean(boolean);
    java.lang.Integer boxInt(int);
}
# Every suspend lambda in the test APK (each runBlocking block) overrides create(Object, Continuation). Left free,
# R8 swaps its parameters, the lambdas override nothing, and runBlocking throws "create(Any?;Continuation) has not
# been overridden" (scripts/check-test-apk.py reports such overrides).
-keep,allowobfuscation class kotlin.coroutines.jvm.internal.BaseContinuationImpl {
    kotlin.coroutines.Continuation create(java.lang.Object,kotlin.coroutines.Continuation);
}
# R8 maps this one in a form the test APK's build cannot apply, so its name stays.
-keep class kotlin.coroutines.jvm.internal.DebugProbesKt {
    void probeCoroutineSuspended(kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlin.coroutines.jvm.internal.SuspendLambda {
    void <init>(int,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlin.coroutines.jvm.internal.SpillingKt {
    java.lang.Object nullOutSpilledVariable(java.lang.Object);
}
-keep,allowobfuscation class kotlin.coroutines.jvm.internal.SuspendFunction
-keep,allowobfuscation class kotlin.enums.EnumEntriesKt {
    kotlin.enums.EnumEntries enumEntries(java.lang.Enum[]);
}
-keep,allowobfuscation class kotlin.io.ByteStreamsKt {
    long copyTo$default(java.io.InputStream,java.io.OutputStream,int,int,java.lang.Object);
}
-keep,allowobfuscation class kotlin.io.CloseableKt {
    void closeFinally(java.io.Closeable,java.lang.Throwable);
}
-keep,allowobfuscation class kotlin.io.FilesKt
-keep,allowobfuscation class kotlin.io.FilesKt__FileReadWriteKt {
    byte[] readBytes(java.io.File);
    java.lang.String readText$default(java.io.File,java.nio.charset.Charset,int,java.lang.Object);
}
-keep,allowobfuscation class kotlin.io.FilesKt__UtilsKt {
    boolean deleteRecursively(java.io.File);
}
-keep,allowobfuscation class kotlin.io.TextStreamsKt {
    java.lang.String readText(java.io.Reader);
}
-keep,allowobfuscation class kotlin.jdk7.AutoCloseableKt {
    void closeFinally(java.lang.AutoCloseable,java.lang.Throwable);
}
-keep,allowobfuscation class kotlin.jvm.internal.Reflection {
    kotlin.reflect.KClass getOrCreateKotlinClass(java.lang.Class);
}
-keep,allowobfuscation class kotlin.jvm.internal.StringCompanionObject {
    kotlin.jvm.internal.StringCompanionObject INSTANCE;
}
-keep,allowobfuscation class kotlin.ranges.ClosedRange
-keep,allowobfuscation class kotlin.ranges.RangesKt {
    int coerceAtLeast(int,int);
}
-keep,allowobfuscation class kotlin.ranges.RangesKt___RangesKt {
    kotlin.ranges.IntRange until(int,int);
}
-keep,allowobfuscation class kotlin.reflect.KClass {
    java.lang.String getSimpleName();
}
-keep,allowobfuscation class kotlin.sequences.SequencesKt {
    kotlin.sequences.Sequence map(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
}
-keep,allowobfuscation class kotlin.sequences.SequencesKt__SequencesKt {
    kotlin.sequences.Sequence asSequence(java.util.Iterator);
}
-keep,allowobfuscation class kotlin.sequences.SequencesKt___SequencesKt {
    java.util.List toList(kotlin.sequences.Sequence);
    kotlin.sequences.Sequence filter(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence map(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
}
-keep,allowobfuscation class kotlin.text.StringsKt
-keep,allowobfuscation class kotlin.text.StringsKt__StringsJVMKt {
    boolean endsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    boolean equals(java.lang.String,java.lang.String,boolean);
    boolean startsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    java.lang.String decodeToString(byte[]);
    java.lang.String repeat(java.lang.CharSequence,int);
    java.lang.String replace$default(java.lang.String,char,char,boolean,int,java.lang.Object);
}
-keep,allowobfuscation class kotlin.text.StringsKt__StringsKt {
    boolean contains$default(java.lang.CharSequence,char,boolean,int,java.lang.Object);
    java.lang.CharSequence trim(java.lang.CharSequence);
    java.lang.String padStart(java.lang.String,int,char);
    java.lang.String removePrefix(java.lang.String,java.lang.CharSequence);
    java.lang.String removeSuffix(java.lang.String,java.lang.CharSequence);
    java.lang.String substringAfterLast$default(java.lang.String,char,java.lang.String,int,java.lang.Object);
}
-keep,allowobfuscation class kotlin.text.UStringsKt {
    java.lang.String toString-V7xB4Y4(int,int);
}
-keep,allowobfuscation class kotlin.time.Duration {
    kotlin.time.Duration$Companion Companion;
}
-keep,allowobfuscation class kotlin.time.DurationKt {
    long toDuration(int,kotlin.time.DurationUnit);
}
-keep,allowobfuscation class kotlinx.coroutines.BuildersKt {
    java.lang.Object runBlocking(kotlin.coroutines.CoroutineContext,kotlin.jvm.functions.Function2);
    java.lang.Object runBlockingK$default(kotlin.coroutines.CoroutineContext,kotlin.jvm.functions.Function2,int,java.lang.Object);
    kotlinx.coroutines.Deferred async(kotlinx.coroutines.CoroutineScope,kotlin.coroutines.CoroutineContext,kotlinx.coroutines.CoroutineStart,kotlin.jvm.functions.Function2);
}
-keep,allowobfuscation class kotlinx.coroutines.BuildersKt__BuildersKt {
    java.lang.Object runBlocking(kotlin.coroutines.CoroutineContext,kotlin.jvm.functions.Function2);
}
-keep,allowobfuscation class kotlinx.coroutines.BuildersKt__Builders_commonKt {
    kotlinx.coroutines.Deferred async(kotlinx.coroutines.CoroutineScope,kotlin.coroutines.CoroutineContext,kotlinx.coroutines.CoroutineStart,kotlin.jvm.functions.Function2);
}
-keep,allowobfuscation class kotlinx.coroutines.BuildersKt__Builders_concurrentKt {
    java.lang.Object runBlockingK$default(kotlin.coroutines.CoroutineContext,kotlin.jvm.functions.Function2,int,java.lang.Object);
}
-keep,allowobfuscation class kotlinx.coroutines.CancellableContinuation {
    void resume(java.lang.Object,kotlin.jvm.functions.Function1);
}
-keep,allowobfuscation class kotlinx.coroutines.CancellableContinuationImpl {
    void <init>(kotlin.coroutines.Continuation,int);
}
-keep,allowobfuscation class kotlinx.coroutines.Deferred {
    java.lang.Object await(kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlinx.coroutines.Dispatchers {
    kotlinx.coroutines.CoroutineDispatcher getIO();
    kotlinx.coroutines.CoroutineDispatcher getUnconfined();
    kotlinx.coroutines.MainCoroutineDispatcher getMain();
}
-keep,allowobfuscation class kotlinx.coroutines.ExecutorsKt {
    kotlinx.coroutines.CoroutineDispatcher from(java.util.concurrent.Executor);
}
-keep,allowobfuscation class kotlinx.coroutines.Job$DefaultImpls {
    void cancel$default(kotlinx.coroutines.Job,java.util.concurrent.CancellationException,int,java.lang.Object);
}
-keep,allowobfuscation class kotlinx.coroutines.TimeoutKt {
    java.lang.Object withTimeout(long,kotlin.jvm.functions.Function2,kotlin.coroutines.Continuation);
    java.lang.Object withTimeout-KLykuaI(long,kotlin.jvm.functions.Function2,kotlin.coroutines.Continuation);
}
-keep,allowobfuscation class kotlinx.coroutines.flow.FlowKt {
    java.lang.Object first(kotlinx.coroutines.flow.Flow,kotlin.coroutines.Continuation);
    java.lang.Object last(kotlinx.coroutines.flow.Flow,kotlin.coroutines.Continuation);
    kotlinx.coroutines.flow.Flow flow(kotlin.jvm.functions.Function2);
}
-keep,allowobfuscation class kotlinx.coroutines.flow.FlowKt__BuildersKt {
    kotlinx.coroutines.flow.Flow flow(kotlin.jvm.functions.Function2);
}
-keep,allowobfuscation class kotlinx.coroutines.flow.FlowKt__ReduceKt {
    java.lang.Object first(kotlinx.coroutines.flow.Flow,kotlin.coroutines.Continuation);
    java.lang.Object last(kotlinx.coroutines.flow.Flow,kotlin.coroutines.Continuation);
}
-keep class kotlinx.coroutines.flow.MutableStateFlow
-keep,allowobfuscation class kotlinx.coroutines.flow.MutableStateFlow {
    java.lang.Object getValue();
    void setValue(java.lang.Object);
}
-keep,allowobfuscation class kotlinx.coroutines.flow.StateFlowKt {
    kotlinx.coroutines.flow.MutableStateFlow MutableStateFlow(java.lang.Object);
}
