function run(args) {
    try {
        ObjC.import('Foundation');
        ObjC.import('Vision');
    } catch (error) {
        return 'LUMINAREAD_VISION_UNAVAILABLE';
    }

    if (!$.VNRecognizeTextRequest) return 'LUMINAREAD_VISION_UNAVAILABLE';
    const request = $.VNRecognizeTextRequest.alloc.init;
    request.recognitionLevel = 0; // VNRequestTextRecognitionLevelAccurate
    const supported = request.respondsToSelector($.NSSelectorFromString('supportedRecognitionLanguagesAndReturnError:'))
        ? request.supportedRecognitionLanguagesAndReturnError(null)
        : $.VNRecognizeTextRequest.supportedRecognitionLanguagesForTextRecognitionLevelRevisionError(
            request.recognitionLevel, request.revision, null);
    if (supported.isNil()) return 'LUMINAREAD_VISION_UNAVAILABLE';
    const available = ObjC.deepUnwrap(supported);
    const languages = args.slice(1).filter(language => available.indexOf(language) !== -1);
    if (languages.length === 0) return 'LUMINAREAD_VISION_UNAVAILABLE';
    request.recognitionLanguages = $(languages);

    const url = $.NSURL.fileURLWithPath(args[0]);
    const handler = $.VNImageRequestHandler.alloc.initWithURLOptions(url, $.NSDictionary.dictionary);
    if (!handler.performRequestsError($.NSArray.arrayWithObject(request), null)) {
        throw new Error('Vision OCR request failed');
    }

    const rows = ['LUMINAREAD_VISION_TSV_1'];
    const observations = request.results;
    for (let i = 0; i < observations.count; i++) {
        const observation = observations.objectAtIndex(i);
        const candidate = observation.topCandidates(1).firstObject;
        if (candidate.isNil()) continue;
        const text = ObjC.unwrap(candidate.string);
        const words = /\S+/g;
        let word;
        while ((word = words.exec(text)) !== null) {
            const range = $.NSMakeRange(word.index, word[0].length);
            const rectangle = candidate.boundingBoxForRangeError(range, null);
            const box = rectangle.isNil() ? observation.boundingBox : rectangle.boundingBox;
            const top = 1 - box.origin.y - box.size.height;
            rows.push([i, box.origin.x, top, box.size.width, box.size.height, word[0]].join('\t'));
        }
    }
    return rows.join('\n');
}
