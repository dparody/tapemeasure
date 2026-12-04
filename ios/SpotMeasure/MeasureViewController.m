#import "MeasureViewController.h"
#import <ARKit/ARKit.h>
#import <AVFoundation/AVFoundation.h>
#import <Photos/Photos.h>

static const NSUInteger MaxReadings = 5;

static UIColor *Color(NSUInteger rgb) {
    return [UIColor colorWithRed:((rgb >> 16) & 255) / 255.0
                           green:((rgb >> 8) & 255) / 255.0
                            blue:(rgb & 255) / 255.0 alpha:1];
}

static UIColor *ReadingColor(NSUInteger identifier) {
    static const NSUInteger colors[] = {0xa5ffd8, 0xffd170, 0x87d9ff, 0xf7aae1, 0xc2bdff};
    return Color(colors[(identifier - 1) % MaxReadings]);
}

static UILabel *Text(CGFloat size, UIColor *color, UIFontWeight weight) {
    UILabel *label = [[UILabel alloc] init];
    label.font = [UIFont systemFontOfSize:size weight:weight];
    label.textColor = color;
    label.numberOfLines = 0;
    return label;
}

static UIButton *Button(NSString *title, BOOL primary, id target, SEL action) {
    UIButtonConfiguration *style = [UIButtonConfiguration filledButtonConfiguration];
    style.baseBackgroundColor = Color(primary ? 0xa5ffd8 : 0x354651);
    style.baseForegroundColor = Color(primary ? 0x10291f : 0xf5f7f8);
    style.cornerStyle = UIButtonConfigurationCornerStyleMedium;
    style.attributedTitle = [[NSAttributedString alloc] initWithString:title
        attributes:@{NSFontAttributeName: [UIFont systemFontOfSize:13 weight:UIFontWeightSemibold]}];
    UIButton *button = [UIButton buttonWithConfiguration:style primaryAction:nil];
    [button.heightAnchor constraintEqualToConstant:48].active = YES;
    [button addTarget:target action:action forControlEvents:UIControlEventTouchUpInside];
    return button;
}

static void UpdateButtonTitle(UIButton *button, NSString *title) {
    UIButtonConfiguration *style = button.configuration;
    if ([style.attributedTitle.string isEqualToString:title]) return;
    style.attributedTitle = [[NSAttributedString alloc] initWithString:title
        attributes:@{NSFontAttributeName: [UIFont systemFontOfSize:13 weight:UIFontWeightSemibold]}];
    button.configuration = style;
}

static void PinPanel(UIStackView *panel, UIView *view, BOOL top) {
    panel.translatesAutoresizingMaskIntoConstraints = NO;
    UILayoutGuide *safe = view.safeAreaLayoutGuide;
    NSLayoutConstraint *edge = top ? [panel.topAnchor constraintEqualToAnchor:safe.topAnchor constant:10]
        : [panel.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor constant:-10];
    [NSLayoutConstraint activateConstraints:@[
        [panel.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:14],
        [panel.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-14],
        edge
    ]];
}

static UIStackView *Panel(NSArray<UIView *> *content) {
    UIStackView *panel = [[UIStackView alloc] initWithArrangedSubviews:content];
    panel.axis = UILayoutConstraintAxisVertical;
    panel.spacing = 8;
    panel.layoutMarginsRelativeArrangement = YES;
    panel.layoutMargins = UIEdgeInsetsMake(12, 14, 12, 14);
    panel.backgroundColor = [Color(0x1b272f) colorWithAlphaComponent:0.95];
    panel.layer.cornerRadius = 18;
    return panel;
}

static simd_float3 Position(matrix_float4x4 transform) {
    return transform.columns[3].xyz;
}

static NSString *DistanceLabel(float distance, BOOL approximate) {
    NSString *unit = distance < 1 ? @"cm" : @"m";
    NSNumberFormatter *formatter = [[NSNumberFormatter alloc] init];
    formatter.minimumFractionDigits = distance < 1 ? 1 : 2;
    formatter.maximumFractionDigits = formatter.minimumFractionDigits;
    NSString *number = [formatter stringFromNumber:@(distance < 1 ? distance * 100 : distance)];
    return [NSString stringWithFormat:@"%@%@ %@", approximate ? @"≈ " : @"", number, unit];
}

@interface Reading : NSObject
@property (strong, nonatomic) ARAnchor *start;
@property (strong, nonatomic) ARAnchor *end;
@property (copy, nonatomic) NSString *label;
@property (strong, nonatomic) UIColor *color;
@end

@implementation Reading
@end

@interface ProjectedReading : NSObject
@property (strong, nonatomic) Reading *reading;
@property (strong, nonatomic) NSValue *start;
@property (strong, nonatomic) NSValue *end;
@end

@implementation ProjectedReading
@end

@interface MeasureOverlay : UIView
@property (copy, nonatomic) NSArray<ProjectedReading *> *readings;
@property (strong, nonatomic) NSValue *pending;
@property (nonatomic) BOOL ready;
- (void)drawPhotoAnnotations;
@end

@implementation MeasureOverlay
- (void)drawLabel:(NSString *)label at:(CGPoint)point color:(UIColor *)color {
    CGRect extent = self.bounds;
    if (!CGRectContainsPoint(extent, point)) return;
    NSDictionary *attributes = @{NSFontAttributeName: [UIFont boldSystemFontOfSize:13],
                                  NSForegroundColorAttributeName: color};
    CGSize size = [label sizeWithAttributes:attributes];
    CGFloat left = MAX(4, MIN(CGRectGetMaxX(extent) - size.width - 16, point.x - size.width / 2));
    CGRect pill = CGRectMake(left - 7, point.y - size.height / 2 - 3, size.width + 14, size.height + 6);
    [[Color(0x17232a) colorWithAlphaComponent:0.93] setFill];
    [[UIBezierPath bezierPathWithRoundedRect:pill cornerRadius:7] fill];
    [label drawAtPoint:CGPointMake(left, point.y - size.height / 2) withAttributes:attributes];
}

- (void)drawDot:(NSValue *)point color:(UIColor *)color {
    if (point == nil) return;
    CGPoint center = point.CGPointValue;
    [Color(0x17232a) setFill];
    [[UIBezierPath bezierPathWithOvalInRect:CGRectMake(center.x - 6, center.y - 6, 12, 12)] fill];
    [color setFill];
    [[UIBezierPath bezierPathWithOvalInRect:CGRectMake(center.x - 4, center.y - 4, 8, 8)] fill];
}

- (void)drawReadings {
    for (ProjectedReading *item in self.readings) {
        UIColor *color = item.reading.color;
        if (item.start != nil && item.end != nil) {
            CGPoint a = item.start.CGPointValue;
            CGPoint b = item.end.CGPointValue;
            UIBezierPath *line = [UIBezierPath bezierPath];
            [line moveToPoint:a];
            [line addLineToPoint:b];
            line.lineCapStyle = kCGLineCapRound;
            line.lineWidth = 5;
            [Color(0x17232a) setStroke];
            [line stroke];
            line.lineWidth = 2;
            [color setStroke];
            [line stroke];
            CGPoint label = CGPointMake((a.x + b.x) / 2, (a.y + b.y) / 2 - 14);
            [self drawLabel:item.reading.label at:label color:color];
        }
        [self drawDot:item.start color:color];
        [self drawDot:item.end color:color];
    }
}

- (void)drawRect:(CGRect)rect {
    [self drawReadings];
    if (self.pending != nil) {
        CGPoint a = self.pending.CGPointValue;
        [self drawDot:self.pending color:Color(0xa5ffd8)];
        [self drawLabel:@"A" at:CGPointMake(a.x, a.y - 18) color:Color(0xa5ffd8)];
    }
    CGPoint center = CGPointMake(CGRectGetMidX(self.bounds), CGRectGetMidY(self.bounds));
    UIBezierPath *circle = [UIBezierPath bezierPathWithOvalInRect:
        CGRectMake(center.x - 15, center.y - 15, 30, 30)];
    circle.lineWidth = 5;
    [Color(0x17232a) setStroke];
    [circle stroke];
    UIColor *aim = self.ready ? Color(0xa5ffd8) : UIColor.whiteColor;
    circle.lineWidth = 2;
    [aim setStroke];
    [circle stroke];
    [aim setFill];
    [[UIBezierPath bezierPathWithOvalInRect:CGRectMake(center.x - 2, center.y - 2, 4, 4)] fill];
}

- (void)drawPhotoAnnotations {
    [self drawReadings];
    CGFloat cell = (CGRectGetWidth(self.bounds) - 28) / 2;
    [self.readings enumerateObjectsUsingBlock:^(ProjectedReading *item, NSUInteger index, BOOL *stop) {
        CGPoint point = CGPointMake(14 + cell / 2 + (index % 2) * cell, 24 + (index / 2) * 25);
        [self drawLabel:item.reading.label at:point color:item.reading.color];
    }];
}
@end

@interface PhotoViewController : UIViewController
@property (strong, nonatomic) UIImage *image;
@end

@implementation PhotoViewController
- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = Color(0x111a20);
    UILabel *title = Text(21, UIColor.whiteColor, UIFontWeightBold);
    title.text = @"Measurement photo";
    UIImageView *preview = [[UIImageView alloc] initWithImage:self.image];
    preview.accessibilityLabel = @"Captured scene and measurements";
    preview.contentMode = UIViewContentModeScaleAspectFit;
    preview.clipsToBounds = YES;
    [preview setContentCompressionResistancePriority:UILayoutPriorityDefaultLow forAxis:UILayoutConstraintAxisVertical];

    UIButton *save = Button(@"Save to Photos", YES, self, @selector(savePhoto));
    UIButton *share = Button(@"Share", NO, self, @selector(sharePhoto:));
    UIButton *done = Button(@"Done", NO, self, @selector(closePhoto));
    UIStackView *actions = [[UIStackView alloc] initWithArrangedSubviews:@[save, share, done]];
    actions.distribution = UIStackViewDistributionFillEqually;
    actions.spacing = 8;
    UIStackView *content = [[UIStackView alloc] initWithArrangedSubviews:@[title, preview, actions]];
    content.axis = UILayoutConstraintAxisVertical;
    content.spacing = 12;
    content.translatesAutoresizingMaskIntoConstraints = NO;
    [self.view addSubview:content];
    UILayoutGuide *safe = self.view.safeAreaLayoutGuide;
    [NSLayoutConstraint activateConstraints:@[
        [content.topAnchor constraintEqualToAnchor:safe.topAnchor constant:16],
        [content.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor constant:-16],
        [content.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:16],
        [content.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-16]
    ]];
}

- (void)showMessage:(NSString *)message {
    if (self.viewIfLoaded.window == nil) return;
    UIAlertController *alert = [UIAlertController alertControllerWithTitle:message
        message:nil preferredStyle:UIAlertControllerStyleAlert];
    [alert addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
    [self presentViewController:alert animated:YES completion:nil];
}

- (void)savePhoto {
    UIImage *image = self.image;
    [PHPhotoLibrary requestAuthorizationForAccessLevel:PHAccessLevelAddOnly handler:^(PHAuthorizationStatus status) {
        if (status != PHAuthorizationStatusAuthorized && status != PHAuthorizationStatusLimited) {
            dispatch_async(dispatch_get_main_queue(), ^{ [self showMessage:@"Allow Photos access in Settings to save."]; });
            return;
        }
        [PHPhotoLibrary.sharedPhotoLibrary performChanges:^{
            [PHAssetChangeRequest creationRequestForAssetFromImage:image];
        } completionHandler:^(BOOL success, NSError *error) {
            dispatch_async(dispatch_get_main_queue(), ^{
                [self showMessage:success ? @"Saved to Photos" : @"Could not save the photo."];
            });
        }];
    }];
}

- (void)sharePhoto:(UIButton *)sender {
    UIActivityViewController *share = [[UIActivityViewController alloc]
        initWithActivityItems:@[self.image] applicationActivities:nil];
    share.popoverPresentationController.sourceView = sender;
    share.popoverPresentationController.sourceRect = sender.bounds;
    [self presentViewController:share animated:YES completion:nil];
}

- (void)closePhoto {
    [self dismissViewControllerAnimated:YES completion:nil];
}
@end

@interface MeasureViewController () <ARSessionDelegate>
@property (strong, nonatomic) ARSCNView *sceneView;
@property (strong, nonatomic) MeasureOverlay *overlay;
@property (strong, nonatomic) UILabel *status;
@property (strong, nonatomic) UILabel *legend;
@property (strong, nonatomic) UIButton *mark;
@property (strong, nonatomic) UIButton *clear;
@property (strong, nonatomic) UIButton *photo;
@property (strong, nonatomic) UIButton *cancelA;
@property (strong, nonatomic) CADisplayLink *displayLink;
@property (strong, nonatomic) ARAnchor *firstMark;
@property (strong, nonatomic) NSMutableArray<Reading *> *readings;
@property (nonatomic) NSUInteger nextReading;
@property (nonatomic) BOOL firstApproximate;
@property (nonatomic) BOOL running;
@property (nonatomic) BOOL interrupted;
@property (nonatomic) BOOL failed;
@end

@implementation MeasureViewController
- (void)viewDidLoad {
    [super viewDidLoad];
    self.readings = [NSMutableArray arrayWithCapacity:MaxReadings];
    self.nextReading = 1;
    self.view.backgroundColor = Color(0x111a20);
    self.sceneView = [[ARSCNView alloc] initWithFrame:self.view.bounds];
    self.sceneView.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    self.sceneView.session.delegate = self;
    self.sceneView.session.delegateQueue = dispatch_get_main_queue();
    [self.view addSubview:self.sceneView];

    self.overlay = [[MeasureOverlay alloc] initWithFrame:self.view.bounds];
    self.overlay.autoresizingMask = self.sceneView.autoresizingMask;
    self.overlay.backgroundColor = UIColor.clearColor;
    self.overlay.userInteractionEnabled = NO;
    [self.view addSubview:self.overlay];

    UILabel *title = Text(22, UIColor.whiteColor, UIFontWeightBold);
    title.text = @"Spot Measure";
    self.cancelA = Button(@"Cancel A", NO, self, @selector(cancelFirstMark));
    self.cancelA.hidden = YES;
    [self.cancelA.widthAnchor constraintEqualToConstant:78].active = YES;
    UIStackView *titleRow = [[UIStackView alloc] initWithArrangedSubviews:@[title, self.cancelA]];
    titleRow.alignment = UIStackViewAlignmentCenter;
    self.legend = Text(14, UIColor.whiteColor, UIFontWeightSemibold);
    self.legend.hidden = YES;
    UIStackView *header = Panel(@[titleRow, self.legend]);
    [self.view addSubview:header];
    PinPanel(header, self.view, YES);

    self.status = Text(15, Color(0xe0e8ed), UIFontWeightRegular);
    self.status.text = @"Starting camera…";
    self.clear = Button(@"Clear", NO, self, @selector(clearReadings));
    self.photo = Button(@"Photo", NO, self, @selector(takePhoto));
    self.mark = Button(@"Mark A", YES, self, @selector(markPoint));
    self.clear.enabled = NO;
    self.photo.enabled = NO;
    self.mark.enabled = NO;
    [self.clear.widthAnchor constraintEqualToConstant:66].active = YES;
    [self.photo.widthAnchor constraintEqualToConstant:66].active = YES;
    [self.mark.widthAnchor constraintEqualToConstant:90].active = YES;
    UIView *spacer = [[UIView alloc] init];
    UIStackView *actions = [[UIStackView alloc] initWithArrangedSubviews:@[self.clear, self.photo, spacer, self.mark]];
    actions.spacing = 8;
    actions.semanticContentAttribute = UISemanticContentAttributeForceLeftToRight;
    UIStackView *controls = Panel(@[self.status, actions]);
    [self.view addSubview:controls];
    PinPanel(controls, self.view, NO);
}

- (UIStatusBarStyle)preferredStatusBarStyle {
    return UIStatusBarStyleLightContent;
}

- (void)viewDidAppear:(BOOL)animated {
    [super viewDidAppear:animated];
    if (!self.running) [self startCamera];
    if (self.displayLink == nil) {
        self.displayLink = [CADisplayLink displayLinkWithTarget:self selector:@selector(updateScene)];
        self.displayLink.preferredFramesPerSecond = 30;
        [self.displayLink addToRunLoop:NSRunLoop.mainRunLoop forMode:NSRunLoopCommonModes];
    }
}

- (void)viewWillDisappear:(BOOL)animated {
    [super viewWillDisappear:animated];
    [self.displayLink invalidate];
    self.displayLink = nil;
}

- (void)startCamera {
    if (!ARWorldTrackingConfiguration.isSupported) {
        self.status.text = @"This device does not support ARKit world tracking.";
        return;
    }
    AVAuthorizationStatus access = [AVCaptureDevice authorizationStatusForMediaType:AVMediaTypeVideo];
    if (access == AVAuthorizationStatusAuthorized) {
        ARWorldTrackingConfiguration *configuration = [[ARWorldTrackingConfiguration alloc] init];
        configuration.worldAlignment = ARWorldAlignmentGravity;
        configuration.planeDetection = ARPlaneDetectionHorizontal | ARPlaneDetectionVertical;
        if ([ARWorldTrackingConfiguration supportsSceneReconstruction:ARSceneReconstructionMesh]) {
            configuration.sceneReconstruction = ARSceneReconstructionMesh;
        }
        [self.sceneView.session runWithConfiguration:configuration];
        self.running = YES;
        self.failed = NO;
    } else if (access == AVAuthorizationStatusNotDetermined) {
        [AVCaptureDevice requestAccessForMediaType:AVMediaTypeVideo completionHandler:^(BOOL granted) {
            dispatch_async(dispatch_get_main_queue(), ^{ [self startCamera]; });
        }];
    } else {
        self.status.text = @"Allow camera access in Settings to measure.";
    }
}

- (BOOL)isTracking:(ARFrame *)frame {
    return self.running && !self.interrupted && !self.failed && frame != nil
        && frame.camera.trackingState == ARTrackingStateNormal;
}

- (NSString *)trackingMessage:(ARFrame *)frame {
    if (self.interrupted) return @"Camera interrupted. Return to the measured scene.";
    switch (frame.camera.trackingStateReason) {
        case ARTrackingStateReasonExcessiveMotion: return @"Move the phone more slowly.";
        case ARTrackingStateReasonInsufficientFeatures: return @"Aim where the camera can see texture or edges.";
        case ARTrackingStateReasonRelocalizing: return @"Aim back at the measured area.";
        default: return @"Move the phone slowly to start tracking.";
    }
}

- (NSDictionary<NSUUID *, ARAnchor *> *)indexAnchors:(ARFrame *)frame {
    NSMutableDictionary<NSUUID *, ARAnchor *> *index = [NSMutableDictionary dictionary];
    for (ARAnchor *anchor in frame.anchors) index[anchor.identifier] = anchor;
    return index;
}

- (nullable ARRaycastResult *)aimResult:(BOOL *)approximate {
    CGPoint center = CGPointMake(CGRectGetMidX(self.sceneView.bounds), CGRectGetMidY(self.sceneView.bounds));
    ARRaycastQuery *surface = [self.sceneView raycastQueryFromPoint:center
        allowingTarget:ARRaycastTargetExistingPlaneGeometry alignment:ARRaycastTargetAlignmentAny];
    ARRaycastQuery *estimated = [self.sceneView raycastQueryFromPoint:center
        allowingTarget:ARRaycastTargetEstimatedPlane alignment:ARRaycastTargetAlignmentAny];
    ARRaycastResult *exactHit = surface ? [self.sceneView.session raycast:surface].firstObject : nil;
    ARRaycastResult *estimatedHit = estimated ? [self.sceneView.session raycast:estimated].firstObject : nil;
    simd_float3 camera = Position(self.sceneView.session.currentFrame.camera.transform);
    if (exactHit && estimatedHit) {
        float exactDepth = simd_distance(Position(exactHit.worldTransform), camera);
        float estimatedDepth = simd_distance(Position(estimatedHit.worldTransform), camera);
        if (estimatedDepth + 0.035f < exactDepth) exactHit = nil;
    }
    *approximate = exactHit == nil;
    return exactHit ?: estimatedHit;
}

- (nullable NSValue *)project:(nullable ARAnchor *)anchor frame:(ARFrame *)frame {
    if (anchor == nil) return nil;
    simd_float3 point = Position(anchor.transform);
    UIInterfaceOrientation orientation = self.view.window.windowScene.interfaceOrientation;
    if (orientation == UIInterfaceOrientationUnknown) orientation = UIInterfaceOrientationPortrait;
    simd_float4 eye = simd_mul([frame.camera viewMatrixForOrientation:orientation],
        (simd_float4){point.x, point.y, point.z, 1});
    if (eye.z >= -0.01f) return nil;
    CGPoint projected = [frame.camera projectPoint:point orientation:orientation
        viewportSize:self.overlay.bounds.size];
    return [NSValue valueWithCGPoint:projected];
}

- (void)updateScene {
    if (!self.running || self.failed) return;
    ARFrame *frame = self.sceneView.session.currentFrame;
    BOOL tracking = [self isTracking:frame];
    NSDictionary<NSUUID *, ARAnchor *> *anchors = tracking ? [self indexAnchors:frame] : @{};
    ARAnchor *start = self.firstMark ? anchors[self.firstMark.identifier] : nil;
    NSMutableArray<ProjectedReading *> *projected = [NSMutableArray arrayWithCapacity:self.readings.count];
    for (Reading *reading in self.readings) {
        ProjectedReading *view = [[ProjectedReading alloc] init];
        view.reading = reading;
        view.start = [self project:anchors[reading.start.identifier] frame:frame];
        view.end = [self project:anchors[reading.end.identifier] frame:frame];
        [projected addObject:view];
    }
    BOOL approximate = NO;
    BOOL ready = tracking && (self.firstMark == nil || start != nil) && [self aimResult:&approximate] != nil;
    self.overlay.readings = projected;
    self.overlay.pending = [self project:start frame:frame];
    self.overlay.ready = ready;
    [self.overlay setNeedsDisplay];

    NSString *markLabel = self.firstMark == nil ? @"Mark A" : @"Mark B";
    UpdateButtonTitle(self.mark, markLabel);
    self.mark.enabled = ready;
    self.clear.enabled = self.firstMark != nil || self.readings.count > 0;
    self.cancelA.hidden = self.firstMark == nil;
    self.photo.enabled = tracking && self.readings.count > 0;
    NSString *hint;
    if (!tracking) hint = [self trackingMessage:frame];
    else if (self.firstMark != nil && start == nil) hint = @"Aim back at the first mark to resume.";
    else if (ready) hint = [NSString stringWithFormat:@"%@Tap %@.", approximate ? @"Estimated point. " : @"", markLabel];
    else hint = @"Aim at the point and move the phone slowly until the crosshair turns green.";
    if (![self.status.text isEqualToString:hint]) self.status.text = hint;
}

- (void)markPoint {
    ARFrame *frame = self.sceneView.session.currentFrame;
    if (![self isTracking:frame]) return;
    ARAnchor *start = self.firstMark ? [self indexAnchors:frame][self.firstMark.identifier] : nil;
    if (self.firstMark != nil && start == nil) return;
    BOOL approximate = NO;
    ARRaycastResult *result = [self aimResult:&approximate];
    if (!result) return;
    ARAnchor *point = [[ARAnchor alloc] initWithTransform:result.worldTransform];
    [self.sceneView.session addAnchor:point];
    if (start == nil) {
        self.firstMark = point;
        self.firstApproximate = approximate;
    } else {
        // ARKit resolves both endpoints in its current metric coordinate system as the phone moves in 3D.
        float distance = simd_distance(Position(start.transform), Position(point.transform));
        Reading *reading = [[Reading alloc] init];
        reading.start = self.firstMark;
        reading.end = point;
        reading.color = ReadingColor(self.nextReading);
        reading.label = [NSString stringWithFormat:@"%lu · %@", (unsigned long)self.nextReading,
            DistanceLabel(distance, self.firstApproximate || approximate)];
        self.nextReading++;
        [self.readings addObject:reading];
        self.firstMark = nil;
        if (self.readings.count > MaxReadings) {
            [self removeReadingAnchors:self.readings.firstObject];
            [self.readings removeObjectAtIndex:0];
        }
        [self updateLegend];
    }
    [self updateScene];
}

- (void)removeReadingAnchors:(Reading *)reading {
    [self.sceneView.session removeAnchor:reading.start];
    [self.sceneView.session removeAnchor:reading.end];
}

- (void)updateLegend {
    NSMutableAttributedString *summary = [[NSMutableAttributedString alloc] init];
    for (Reading *reading in self.readings) {
        if (summary.length > 0) [summary appendAttributedString:[[NSAttributedString alloc] initWithString:@"   "]];
        [summary appendAttributedString:[[NSAttributedString alloc] initWithString:reading.label
            attributes:@{NSForegroundColorAttributeName:reading.color}]];
    }
    self.legend.attributedText = summary;
    self.legend.hidden = summary.length == 0;
}

- (void)cancelFirstMark {
    if (self.firstMark == nil) return;
    [self.sceneView.session removeAnchor:self.firstMark];
    self.firstMark = nil;
    [self updateScene];
}

- (void)clearReadings {
    for (Reading *reading in self.readings) [self removeReadingAnchors:reading];
    [self.readings removeAllObjects];
    self.nextReading = 1;
    [self cancelFirstMark];
    [self updateLegend];
    [self updateScene];
}

- (void)takePhoto {
    if (!self.photo.enabled || self.presentedViewController != nil) return;
    [self updateScene];
    if (!self.photo.enabled) return;
    UIImage *camera = [self.sceneView snapshot];
    if (camera.size.width <= 0 || camera.size.height <= 0) return;
    UIGraphicsImageRenderer *renderer = [[UIGraphicsImageRenderer alloc] initWithSize:self.overlay.bounds.size];
    UIImage *capture = [renderer imageWithActions:^(UIGraphicsImageRendererContext *context) {
        [camera drawInRect:self.overlay.bounds];
        [self.overlay drawPhotoAnnotations];
    }];
    PhotoViewController *preview = [[PhotoViewController alloc] init];
    preview.image = capture;
    preview.modalPresentationStyle = UIModalPresentationPageSheet;
    [self presentViewController:preview animated:YES completion:nil];
}

- (void)sessionWasInterrupted:(ARSession *)session {
    self.interrupted = YES;
    [self updateScene];
}

- (void)sessionInterruptionEnded:(ARSession *)session {
    self.interrupted = NO;
    [self updateScene];
}

- (BOOL)sessionShouldAttemptRelocalization:(ARSession *)session {
    return YES;
}

- (void)session:(ARSession *)session didFailWithError:(NSError *)error {
    self.failed = YES;
    self.mark.enabled = NO;
    self.photo.enabled = NO;
    self.overlay.ready = NO;
    [self.overlay setNeedsDisplay];
    self.status.text = @"AR tracking stopped. Reopen Spot Measure to start again.";
}
@end
