use super::*;

pub(super) fn features(u: &V) -> Vec<&'static str> {
    if ty(u) != "premiumFeatures" {
        return Vec::new();
    }
    let mut list = Vec::new();
    for feature in array(&u["features"]) {
        let title = match ty(feature) {
            "premiumFeatureIncreasedLimits" => tr!("Увеличенные лимиты", "Higher limits"),
            "premiumFeatureIncreasedUploadFileSize" => {
                tr!("Загрузка больших файлов", "Larger uploads")
            }
            "premiumFeatureImprovedDownloadSpeed" => tr!("Ускоренная загрузка", "Faster downloads"),
            "premiumFeatureVoiceRecognition" => {
                tr!("Расшифровка голосовых сообщений", "Voice transcription")
            }
            "premiumFeatureDisabledAds" => tr!("Отключение рекламы Telegram", "No Telegram ads"),
            "premiumFeatureUniqueReactions" => tr!("Эксклюзивные реакции", "Exclusive reactions"),
            "premiumFeatureUniqueStickers" => tr!("Премиум-стикеры", "Premium stickers"),
            "premiumFeatureCustomEmoji" => tr!("Пользовательские эмодзи", "Custom emoji"),
            "premiumFeatureAdvancedChatManagement" => {
                tr!("Управление списком чатов", "Advanced chat management")
            }
            "premiumFeatureProfileBadge" => tr!("Значок Premium", "Premium badge"),
            "premiumFeatureEmojiStatus" => tr!("Эмодзи-статусы", "Emoji statuses"),
            "premiumFeatureAnimatedProfilePhoto" => {
                tr!("Анимированное фото профиля", "Animated profile photo")
            }
            "premiumFeatureForumTopicIcon" => tr!("Значки тем форума", "Forum topic icons"),
            "premiumFeatureAppIcons" => tr!("Значки приложения", "App icons"),
            "premiumFeatureRealTimeChatTranslation" => {
                tr!("Перевод целых чатов", "Real-time chat translation")
            }
            "premiumFeatureUpgradedStories" => {
                tr!("Дополнительные возможности историй", "More story features")
            }
            "premiumFeatureChatBoost" => {
                tr!("Голоса для каналов и групп", "Channel and group boosts")
            }
            "premiumFeatureAccentColor" => tr!("Цвет имени", "Name color"),
            "premiumFeatureBackgroundForBoth" => tr!("Общие обои чата", "Wallpaper for both sides"),
            "premiumFeatureSavedMessagesTags" => tr!("Метки в Избранном", "Saved Messages tags"),
            "premiumFeatureMessagePrivacy" => {
                tr!("Ограничение входящих сообщений", "Message privacy")
            }
            "premiumFeatureLastSeenTimes" => tr!("Время последнего посещения", "Last seen times"),
            "premiumFeatureBusiness" => tr!("Telegram для бизнеса", "Telegram Business"),
            "premiumFeatureMessageEffects" => tr!("Эффекты сообщений", "Message effects"),
            "premiumFeatureChecklists" => tr!("Списки дел", "Checklists"),
            "premiumFeaturePaidMessages" => tr!("Платные сообщения", "Paid messages"),
            "premiumFeatureProtectPrivateChatContent" => {
                tr!("Защита содержимого личных чатов", "Protected private chats")
            }
            "premiumFeatureTextComposition" => {
                tr!("Инструменты для работы с текстом", "Writing tools")
            }
            "premiumFeatureRichMessages" => {
                tr!("Расширенное оформление сообщений", "Rich messages")
            }
            _ => continue,
        };
        if !list.contains(&title) {
            list.push(title);
        }
    }
    list
}

pub(super) fn transaction(v: &V) -> &'static str {
    match ty(v) {
        "starTransactionTypePremiumBotDeposit" => {
            tr!("Пополнение через PremiumBot", "Top-up via PremiumBot")
        }
        "starTransactionTypeAppStoreDeposit" => {
            tr!("Пополнение через App Store", "App Store top-up")
        }
        "starTransactionTypeGooglePlayDeposit" => {
            tr!("Пополнение через Google Play", "Google Play top-up")
        }
        "starTransactionTypeFragmentDeposit" => tr!("Пополнение через Fragment", "Fragment top-up"),
        "starTransactionTypeUserDeposit" => tr!("Подаренные звёзды", "Gifted Stars"),
        "starTransactionTypeGiveawayDeposit" => tr!("Выигрыш в розыгрыше", "Giveaway prize"),
        "starTransactionTypeFragmentWithdrawal" => {
            tr!("Вывод через Fragment", "Fragment withdrawal")
        }
        "starTransactionTypeTelegramAdsWithdrawal" => tr!("Оплата рекламы", "Telegram Ads payment"),
        "starTransactionTypeTelegramApiUsage" => {
            tr!("Использование Telegram API", "Telegram API usage")
        }
        "starTransactionTypeBotPaidMediaPurchase"
        | "starTransactionTypeChannelPaidMediaPurchase" => {
            tr!("Покупка платного медиа", "Paid media purchase")
        }
        "starTransactionTypeBotPaidMediaSale" | "starTransactionTypeChannelPaidMediaSale" => {
            tr!("Продажа платного медиа", "Paid media sale")
        }
        "starTransactionTypeBotInvoicePurchase" => tr!("Оплата счёта бота", "Bot invoice payment"),
        "starTransactionTypeBotInvoiceSale" => {
            tr!("Получена оплата по счёту", "Invoice payment received")
        }
        "starTransactionTypeBotSubscriptionPurchase" => tr!("Подписка на бота", "Bot subscription"),
        "starTransactionTypeBotSubscriptionSale" => tr!(
            "Оплата подписки на бота",
            "Bot subscription payment received"
        ),
        "starTransactionTypeChannelSubscriptionPurchase" => {
            tr!("Подписка на канал", "Channel subscription")
        }
        "starTransactionTypeChannelSubscriptionSale" => tr!(
            "Оплата подписки на канал",
            "Channel subscription payment received"
        ),
        "starTransactionTypeGiftAuctionBid" => {
            tr!("Ставка на аукционе подарков", "Gift auction bid")
        }
        "starTransactionTypeGiftPurchase" | "starTransactionTypeUpgradedGiftPurchase" => {
            tr!("Покупка подарка", "Gift purchase")
        }
        "starTransactionTypeGiftPurchaseOffer" => {
            tr!("Предложение о покупке подарка", "Gift purchase offer")
        }
        "starTransactionTypeGiftTransfer" => tr!("Передача подарка", "Gift transfer"),
        "starTransactionTypeGiftOriginalDetailsDrop" => {
            tr!("Удаление сведений о подарке", "Gift details removal")
        }
        "starTransactionTypeGiftSale" | "starTransactionTypeUpgradedGiftSale" => {
            tr!("Продажа подарка", "Gift sale")
        }
        "starTransactionTypeGiftUpgrade" | "starTransactionTypeGiftUpgradePurchase" => {
            tr!("Улучшение подарка", "Gift upgrade")
        }
        "starTransactionTypeChannelPaidReactionSend" => {
            tr!("Платная реакция на пост", "Paid post reaction")
        }
        "starTransactionTypeChannelPaidReactionReceive" => {
            tr!("Получена платная реакция", "Paid reaction received")
        }
        "starTransactionTypeAffiliateProgramCommission" => {
            tr!("Комиссия партнёрской программы", "Affiliate commission")
        }
        "starTransactionTypePaidMessageSend" => tr!("Платное сообщение", "Paid message"),
        "starTransactionTypePaidMessageReceive" => {
            tr!("Получено платное сообщение", "Paid message received")
        }
        "starTransactionTypePaidGroupCallMessageSend"
        | "starTransactionTypePaidGroupCallMessageReceive" => {
            tr!("Сообщение в групповом звонке", "Group call message")
        }
        "starTransactionTypePaidGroupCallReactionSend"
        | "starTransactionTypePaidGroupCallReactionReceive" => {
            tr!("Реакция в групповом звонке", "Group call reaction")
        }
        "starTransactionTypeSuggestedPostPaymentSend"
        | "starTransactionTypeSuggestedPostPaymentReceive" => {
            tr!("Оплата предложенного поста", "Suggested post payment")
        }
        "starTransactionTypePremiumPurchase" => {
            tr!("Покупка Telegram Premium", "Telegram Premium purchase")
        }
        "starTransactionTypeBusinessBotTransferSend"
        | "starTransactionTypeBusinessBotTransferReceive" => {
            tr!("Перевод через бизнес-бота", "Business bot transfer")
        }
        "starTransactionTypePublicPostSearch" => {
            tr!("Поиск публичных постов", "Public post search")
        }
        _ => tr!("Операция со звёздами", "Stars transaction"),
    }
}
